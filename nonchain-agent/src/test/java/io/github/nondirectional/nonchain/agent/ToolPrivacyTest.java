package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;
import java.util.stream.Stream;

import static org.junit.jupiter.api.Assertions.*;

class ToolPrivacyTest {
    private record Write(String value) {}
    private static final ResourceKey<String> CLIENT = ResourceKey.of("secret-key", String.class);

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(new RunIdentity("tenant-secret", "user-secret"))
                .sessionId("session-secret").input("go").allowContentRecording(true);
    }

    private static ScriptedChatModel model() {
        return ScriptedChatModel.of(ModelResponse.tools(List.of(
                new ToolCall("model-call-private", "write", "{\"value\":\"model-argument-private\"}"))),
                ModelResponse.text("done"));
    }

    @Test
    void onlyFixedCodesAreEverRepresentableAsDenials() {
        var names = Stream.of(ToolResult.DenialCode.values()).map(Enum::name).collect(Collectors.toSet());
        assertEquals(Set.of("TOOL_NOT_AVAILABLE", "TOOL_DENIED", "TOOL_TARGET_NOT_ALLOWED",
                "TOOL_TARGET_NOT_FOUND", "TOOL_AUTH_ERROR"), names);
        assertThrows(NullPointerException.class, () -> new ToolResult.Denied(null));
        for (var code : ToolResult.DenialCode.values()) {
            var action = new ToolAction("call", new ToolResult.Denied(code));
            assertEquals(Message.toolResult("call", code.name()), action.asMessage());
        }
    }

    @Test
    void noPolicyDiagnosticsOrDeniedArgumentsInProgressReplayDiagnosticsOrTrace() {
        for (boolean throwing : List.of(false, true)) {
            var calls = new AtomicInteger();
            var model = model();
            var store = new InMemoryTraceStore(1);
            var observed = new ArrayList<String>();
            var errors = new ArrayList<RuntimeException>();
            var inputs = new ArrayList<ToolAccess>();
            var events = new ArrayList<RunEvent>();
            var tool = Tool.define("write", "write", Write.class, Integer.class, (c, i) -> calls.incrementAndGet());
            var spec = AgentSpec.builder().name("test").model(model).tools(tool).build();
            var request = request().resource(CLIENT, "resource-secret").onEvent(events::add).build();
            var telemetry = Telemetry.recording(store, (owner, field, value) -> {
                observed.add(value);
                return value;
            });
            try (var runtime = AgentRuntime.builder().telemetry(telemetry)
                    .diagnostics((id, failure) -> errors.add(failure)).authorization(a -> {
                        inputs.add(a);
                        if (a.discovery()) {
                            return true;
                        }
                        if (throwing) {
                            throw new IllegalArgumentException("policy-secret " + a.context().require(CLIENT));
                        }
                        return false;
                    }).build()) {
                var handle = runtime.start(spec, request, ignored -> {});
                var result = handle.await();
                var replay = new ArrayList<RunEvent>();
                handle.subscribe(replay::add).close();
                assertEquals(events, replay);
                var code = throwing ? ToolResult.DenialCode.TOOL_AUTH_ERROR : ToolResult.DenialCode.TOOL_DENIED;
                assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 1, 1, code)),
                        events.stream().filter(RunEvent.ToolDenied.class::isInstance).toList());
                assertEquals(0, calls.get());
                assertTrue(errors.isEmpty());
                assertEquals("done", result.output());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertTrue(inputs.stream().anyMatch(a -> !a.discovery()));
                var trace = store.find(SessionKey.of(spec, request), result.runId()).orElseThrow();
                var exported = TraceCodec.encode(trace);
                var dump = exported + events + observed + inputs + result + result.steps();
                assertFalse(dump.contains("private"));
                assertFalse(dump.contains("secret"));
                var messages = model.calls().getLast().request().messages();
                assertEquals(Message.toolResult("model-call-private", code.name()), messages.getLast());
                for (var message : messages) {
                    assertFalse(message.text().contains("secret"));
                    assertTrue(message.toolCalls().stream().noneMatch(c -> c.arguments().contains("secret")));
                }
                model.assertExhausted();
            }
        }
    }

    @Test
    void missingResourcesAndPrivateHandlerFailuresBecomeSafeResults() {
        for (boolean present : List.of(false, true)) {
            var model = model();
            var tool = Tool.define("write", "write", Write.class, String.class, (c, i) -> {
                throw new IllegalArgumentException("handler-secret " + c.require(CLIENT));
            });
            var spec = AgentSpec.builder().name("test").model(model).tools(tool).build();
            var request = request();
            if (present) {
                request.resource(CLIENT, "resource-secret");
            }
            var input = request.build();
            var store = new InMemoryTraceStore(1);
            var errors = new ArrayList<RuntimeException>();
            try (var runtime = AgentRuntime.builder().authorization(a -> true)
                    .telemetry(Telemetry.recording(store, (owner, field, value) -> value))
                    .diagnostics((id, failure) -> errors.add(failure)).build()) {
                var result = runtime.run(spec, input);
                assertEquals(RunStatus.COMPLETED, result.status());
                assertInstanceOf(ToolResult.Failed.class, result.steps().getFirst().toolResults().getFirst().result());
                assertEquals(Message.toolResult("model-call-private", "TOOL_FAILED"),
                        model.calls().getLast().request().messages().getLast());
                assertTrue(errors.isEmpty());
                var trace = store.find(SessionKey.of(spec, input), result.runId()).orElseThrow();
                assertFalse(TraceCodec.encode(trace).contains("secret"));
                assertFalse(TraceCodec.encode(trace).contains("model-argument-private"));
            }
        }
    }
}
