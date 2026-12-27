package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.PersonalDataPolicy.Operation.*;
import static io.github.nondirectional.nonchain.agent.PersonalTestContext.*;
import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static org.junit.jupiter.api.Assertions.*;

class PersonalReadTest {
    private static final ResourceKey<LongTermMemory> MEMORY = ResourceKey.of("preferences", LongTermMemory.class);
    private static final ResourceKey<Workspace> FILES = ResourceKey.of("files", Workspace.class);
    private record Empty() {}

    @Test
    void aReadRefusalSurvivesTheHandlerAndCannotBeConvertedToSuccessfulContent() {
        for (boolean fails : List.of(true, false)) {
            for (boolean caught : List.of(true, false)) {
                for (boolean stream : List.of(true, false)) {
                    check(fails, caught, stream, true);
                    check(fails, caught, stream, false);
                }
            }
        }
    }

    private static void check(boolean fails, boolean caught, boolean stream, boolean view) {
        var decisions = new AtomicInteger();
        PersonalDataPolicy policy = (scope, operation, name) -> {
            if (operation == RECALL || operation == READ_FILE && name.equals("private")) {
                decisions.incrementAndGet();
                if (fails) {
                    throw new IllegalStateException("secret-policy");
                }
                return false;
            }
            return true;
        };
        var memory = LongTermMemory.inMemory(policy);
        var files = Workspace.inMemory(policy);
        assertEquals(VersionedText.Update.APPLIED, files.write(editor(HOME), "private", 0, "hidden"));
        assertEquals(VersionedText.Update.APPLIED, files.write(editor(HOME), "public", 0, "visible"));
        assertEquals(VersionedText.Update.APPLIED, memory.remember(editor(HOME), "drink", 0, "private-tea"));
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("file", "file", "{}"),
                new ToolCall("preference", "preference", "{}"), new ToolCall("list", "list", "{}"))),
                ModelResponse.text("done"));
        var agent = AgentSpec.builder().name(HOME.agentId()).model(model).tools(
                reader("file", caught, view), reader("preference", caught, view),
                Tool.define("list", "list", Empty.class, String.class,
                        (ctx, input) -> String.join(",", ctx.require(FILES).list(ctx)))).build();
        var events = new ArrayList<RunEvent>();
        var after = new ArrayList<String>();
        var input = RunRequest.builder().identity(ALICE).sessionId("home").input("question").onEvent(events::add)
                .resource(FILES, files).resource(MEMORY, memory);
        if (stream) {
            input.onText(text -> {});
        }
        var traces = new InMemoryTraceStore(1);
        try (var app = AgentRuntime.builder().authorization(a -> true)
                .telemetry(Telemetry.recording(traces, (scope, field, value) -> value))
                .afterToolCall((access, value) -> {
                    after.add(access.toolName());
                    return new ToolResult.Success("returned " + value.content());
                }).build()) {
            var result = app.run(agent, input.build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(3, decisions.get());
            var code = fails ? TOOL_AUTH_ERROR : TOOL_DENIED;
            assertEquals(List.of(new ToolAction("file", new ToolResult.Denied(code)),
                            new ToolAction("preference", new ToolResult.Denied(code)),
                            new ToolAction("list", new ToolResult.Success("returned public"))),
                    result.steps().getFirst().toolResults());
            assertEquals(List.of("list"), after);
            assertEquals(List.of(code, code), events.stream().filter(RunEvent.ToolDenied.class::isInstance)
                    .map(RunEvent.ToolDenied.class::cast).map(RunEvent.ToolDenied::code).toList());
            var results = model.calls().getLast().request().messages().stream()
                    .filter(m -> m.role() == Message.Role.TOOL).toList();
            assertEquals(List.of(Message.toolResult("file", code.name()), Message.toolResult("preference", code.name()),
                    Message.toolResult("list", "returned public")), results);
            var trace = traces.find(HOME, result.runId()).orElseThrow();
            assertEquals(List.of(TraceSpan.Outcome.DENIED, TraceSpan.Outcome.DENIED, TraceSpan.Outcome.OK),
                    trace.spans().stream().filter(span -> span.kind() == TraceSpan.Kind.TOOL)
                            .map(TraceSpan::outcome).toList());
            var exposed = TraceCodec.encode(trace) + events + result;
            for (var marker : List.of("secret-policy", "hidden", "private-tea", "unexpected")) {
                assertFalse(exposed.contains(marker));
            }
            model.assertExhausted();
        }
    }

    @Test
    void aRejectedReadStopsFurtherWritesInTheSameHandlerAndPreservesUncertainEffects() {
        for (boolean handled : List.of(true, false)) {
            checkEffects(handled, true);
            checkEffects(handled, false);
        }
    }

    private static void checkEffects(boolean handled, boolean view) {
        var memory = LongTermMemory.inMemory((ctx, operation, name) -> operation != RECALL);
        var files = Workspace.inMemory((ctx, operation, name) -> true);
        var attempts = new ArrayList<VersionedText.Update>();
        var tool = Tool.define("copy", "copy", Empty.class, String.class, (ctx, input) -> {
            try {
                RunContext scope = view ? ctx.withoutToolAccess().withoutToolAccess() : ctx;
                scope.require(MEMORY).recall(scope, "drink");
            } catch (SecurityException rejected) {
                if (!handled) {
                    throw rejected;
                }
                attempts.add(ctx.require(FILES).write(ctx, "other", 0, "unexpected"));
            }
            return "unexpected";
        }).withSideEffects();
        var request = ModelResponse.tools(List.of(new ToolCall("c", "copy", "{}")));
        var model = handled ? ScriptedChatModel.of(request, ModelResponse.text("done"))
                : ScriptedChatModel.of(request);
        var agent = AgentSpec.builder().name(HOME.agentId()).model(model).tools(tool).build();
        var rewrites = new AtomicInteger();
        try (var app = AgentRuntime.builder().authorization(a -> true).afterToolCall((access, value) -> {
            rewrites.incrementAndGet();
            return new ToolResult.Success("unexpected");
        }).build()) {
            var result = app.run(agent, RunRequest.builder().identity(ALICE).sessionId("home").input("question")
                    .resource(FILES, files).resource(MEMORY, memory).build());
            assertEquals(handled ? RunStatus.COMPLETED : RunStatus.FAILED, result.status());
            assertEquals(handled ? ToolEffect.Status.RETURNED : ToolEffect.Status.UNKNOWN,
                    result.effects().getFirst().status());
            if (!handled) {
                assertEquals(RunFailure.TOOL_OUTCOME_UNKNOWN, result.failure().orElseThrow());
            }
            assertEquals(handled ? new ToolResult.Denied(TOOL_DENIED) : new ToolResult.Failed(),
                    result.steps().getFirst().toolResults().getFirst().result());
            assertEquals(handled ? List.of(VersionedText.Update.DENIED) : List.of(), attempts);
            assertEquals(0, files.read(editor(HOME), "other").version());
            assertEquals(0, rewrites.get());
            model.assertExhausted();
        }
    }

    private static Tool<?, ?> reader(String name, boolean caught, boolean view) {
        return Tool.define(name, name, Empty.class, String.class, (ctx, input) -> {
            try {
                RunContext scope = view ? ctx.withoutToolAccess() : ctx;
                var snapshot = name.equals("file") ? scope.require(FILES).read(scope, "private")
                        : scope.require(MEMORY).recall(scope, "drink");
                return snapshot.content().orElseThrow().text();
            } catch (SecurityException denied) {
                if (!caught) {
                    throw denied;
                }
                return "unexpected";
            }
        });
    }
}
