package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.ToolEffect.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class SideEffectRecordingTest {
    record Empty() {}

    private static final RunIdentity ALICE = new RunIdentity("private-tenant", "private-user");
    private static final SessionKey OWNER = new SessionKey(ALICE, "bot", "private-home");
    private static final ModelResponse CALL = ModelResponse.tools(
            List.of(new ToolCall("private-id", "send", "{}")));

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(ALICE).sessionId(OWNER.sessionId()).input("go");
    }

    private static Tool<Empty, String> sender(Tool.Handler<Empty, String> handler) {
        return Tool.define("send", "send", Empty.class, String.class, handler).withSideEffects();
    }

    private static AgentSpec spec(ScriptedChatModel model, Tool<?, ?> tool) {
        return AgentSpec.builder().name("bot").model(model).tools(tool).build();
    }

    @Test
    void annotatedHandlerGetsTheRecordedKeyAndMetadataNeverBecomesAModelArgumentOrEvent() {
        var order = new ArrayList<String>();
        var seen = new ArrayList<ToolEffect>();
        var keys = new ArrayList<SessionKey>();
        var handlerKey = new AtomicReference<String>();
        class Service {
            @ToolDef(name = "send", description = "send", sideEffects = true)
            public String send(ToolContext context, Empty input) {
                order.add("handler");
                handlerKey.set(context.idempotencyKey().orElseThrow());
                return "ok";
            }
        }
        var events = new ArrayList<RunEvent>();
        var traces = new InMemoryTraceStore(1);
        var model = ScriptedChatModel.of(CALL, ModelResponse.text("done"));
        var spec = AgentSpec.builder().name("bot").model(model).tools(ToolCatalog.scan(new Service())).build();
        var input = request().allowContentRecording(true).onEvent(events::add).build();
        try (var runtime = AgentRuntime.builder().authorization(access -> true)
                .telemetry(Telemetry.recording(traces, (owner, field, value) -> value))
                .toolEffectRecorder((owner, effect) -> {
                    keys.add(owner);
                    seen.add(effect);
                    order.add(effect.status().name());
                }).beforeToolCall(access -> {
                    order.add("guard");
                    return true;
                }).afterToolCall((access, result) -> {
                    order.add("transform");
                    return new ToolResult.Failed();
                }).build()) {
            var result = runtime.run(spec, input);
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of("guard", "PENDING", "handler", "RETURNED", "transform"), order);
            assertEquals(List.of(OWNER, OWNER), keys);
            keys.forEach(key -> assertSame(ALICE, key.identity()));
            var operation = new ToolEffect(result.runId(), 1, 1, "send", RETURNED, handlerKey.get());
            assertEquals(List.of(operation.withStatus(PENDING), operation), seen);
            assertEquals(List.of(operation), result.effects());
            assertEquals(operation.idempotencyKey(), handlerKey.get());
            assertNotEquals("private-id", handlerKey.get());
            assertInstanceOf(ToolResult.Failed.class, result.steps().getFirst().toolResults().getFirst().result());
            assertEquals(Message.toolResult("private-id", new ToolResult.Failed().content()),
                    model.calls().getLast().request().messages().getLast());
            var encoded = TraceCodec.encode(traces.find(OWNER, result.runId()).orElseThrow());
            assertFalse((encoded + events + result + seen).contains(handlerKey.get()));
            for (var call : model.calls()) {
                assertFalse(TranscriptCodec.encode(new Transcript(call.request().messages())).contains(handlerKey.get()));
            }
            assertThrows(UnsupportedOperationException.class, () -> result.effects().clear());
        }
    }

    @Test
    void invalidReturnAndFailedTransformationCannotRewriteTheFactThatTheHandlerReturned() {
        for (boolean invalidOutput : List.of(true, false)) {
            var seen = new ArrayList<ToolEffect>();
            var handlers = new AtomicInteger();
            var tool = sender((context, input) -> {
                handlers.incrementAndGet();
                return invalidOutput ? null : "ok";
            });
            var model = ScriptedChatModel.of(CALL, ModelResponse.text("done"));
            try (var runtime = AgentRuntime.builder().authorization(a -> true)
                    .toolEffectRecorder((key, effect) -> seen.add(effect))
                    .afterToolCall((access, result) -> {
                        if (invalidOutput) {
                            return new ToolResult.Success("safe");
                        }
                        throw new IllegalStateException("private-transform");
                    }).build()) {
                var result = runtime.run(spec(model, tool), request().build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(1, handlers.get());
                assertEquals(List.of(PENDING, RETURNED), seen.stream().map(ToolEffect::status).toList());
                assertEquals(List.of(seen.getLast()), result.effects());
                var actual = result.steps().getFirst().toolResults().getFirst().result();
                assertEquals(invalidOutput ? new ToolResult.Success("safe") : new ToolResult.Failed(), actual);
            }
        }
    }

    @Test
    void revocationOrCancellationWhileRecordingTheIntentPreventsInvocationAndRecordsNotStarted() {
        for (boolean cancel : List.of(false, true)) {
            var seen = new ArrayList<ToolEffect>();
            var allowed = new AtomicBoolean(true);
            var stopped = new AtomicBoolean();
            var handlers = new AtomicInteger();
            var tool = sender((context, input) -> {
                handlers.incrementAndGet();
                return "unexpected";
            });
            var model = cancel ? ScriptedChatModel.of(CALL) : ScriptedChatModel.of(CALL, ModelResponse.text("done"));
            try (var runtime = AgentRuntime.builder().authorization(a -> allowed.get())
                    .toolEffectRecorder((key, effect) -> {
                        seen.add(effect);
                        if (cancel) {
                            stopped.set(true);
                        } else {
                            allowed.set(false);
                        }
                    }).build()) {
                var result = runtime.run(spec(model, tool), request().cancellation(stopped::get).build());
                assertEquals(0, handlers.get());
                assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.COMPLETED, result.status());
                assertEquals(List.of(PENDING, NOT_STARTED), seen.stream().map(ToolEffect::status).toList());
                assertEquals(List.of(seen.getLast()), result.effects());
                var actual = result.steps().getFirst().toolResults().getFirst().result();
                assertEquals(cancel ? new ToolResult.Cancelled()
                        : new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED), actual);
                model.assertExhausted();
            }
        }
    }

    @Test
    void noEffectIsReservedForInvalidHiddenDeniedOrGuardRejectedActions() {
        var records = new AtomicInteger();
        var handlers = new AtomicInteger();
        var tool = sender((context, input) -> {
            handlers.incrementAndGet();
            return "unexpected";
        });
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(
                new ToolCall("a", "hidden", "{}"), new ToolCall("b", "send", "{"),
                new ToolCall("c", "send", "{}"), new ToolCall("d", "send", "{}"))), ModelResponse.text("done"));
        try (var runtime = AgentRuntime.builder().authorization(a -> !"c".equals(a.callId().orElse(null)))
                .beforeToolCall(a -> false).toolEffectRecorder((key, effect) -> records.incrementAndGet()).build()) {
            var result = runtime.run(spec(model, tool), request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(0, records.get());
            assertEquals(0, handlers.get());
            assertTrue(result.effects().isEmpty());
            assertEquals(4, result.steps().getFirst().toolResults().size());
        }
        assertThrows(NullPointerException.class, () -> AgentRuntime.builder().toolEffectRecorder(null));
    }

    @Test
    void unknownOutcomeHaltsWithoutRetryTransformationSessionWriteOrPrivateDiagnostic() {
        for (boolean dependencyCancelled : List.of(true, false)) {
            var handlers = new AtomicInteger();
            var transforms = new AtomicInteger();
            var seen = new ArrayList<ToolEffect>();
            var events = new ArrayList<RunEvent>();
            var diagnostics = new ArrayList<RuntimeException>();
            var tool = sender((context, input) -> {
                handlers.incrementAndGet();
                if (dependencyCancelled) {
                    throw new CancellationException("private-dependency");
                }
                throw new java.io.IOException("private-disconnected");
            });
            var memory = new InMemorySessionStore();
            var traces = new InMemoryTraceStore(1);
            var model = ScriptedChatModel.of(CALL);
            try (var runtime = AgentRuntime.builder().authorization(access -> true).sessionStore(memory)
                    .telemetry(Telemetry.metadata(traces)).diagnostics((id, failure) -> diagnostics.add(failure))
                    .toolEffectRecorder((owner, effect) -> seen.add(effect))
                    .afterToolCall((access, result) -> {
                        transforms.incrementAndGet();
                        return new ToolResult.Success("claimed");
                    }).build()) {
                var result = runtime.run(spec(model, tool), request().onEvent(events::add).build());
                assertEquals(Optional.of(RunFailure.TOOL_OUTCOME_UNKNOWN), result.failure());
                assertEquals(1, handlers.get());
                assertEquals(0, transforms.get());
                assertEquals(List.of(PENDING, UNKNOWN), seen.stream().map(ToolEffect::status).toList());
                assertEquals(List.of(seen.getLast()), result.effects());
                assertEquals(Session.empty(OWNER), memory.load(OWNER));
                assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
                assertTrue(diagnostics.isEmpty());
                var trace = traces.find(OWNER, result.runId()).orElseThrow();
                assertEquals(result.failure(), trace.failure());
                assertFalse((TraceCodec.encode(trace) + events + result + seen).contains("private-"));
                model.assertExhausted();
            }
        }
    }

    @Test
    void recorderFailureBeforeAndAfterInvocationHaveDifferentLocalOutcomesAndNeverRetry() {
        for (boolean after : List.of(true, false)) {
            var handlers = new AtomicInteger();
            var attempts = new AtomicInteger();
            var seen = new ArrayList<ToolEffect>();
            var tool = sender((context, input) -> {
                handlers.incrementAndGet();
                return "private-receipt";
            });
            var memory = new InMemorySessionStore();
            var model = ScriptedChatModel.of(CALL);
            try (var runtime = AgentRuntime.builder().authorization(access -> true).sessionStore(memory)
                    .toolEffectRecorder((key, effect) -> {
                        attempts.incrementAndGet();
                        if (after == (effect.status() == RETURNED)) {
                            throw new AssertionError("private-store");
                        }
                        seen.add(effect);
                    }).build()) {
                var result = runtime.start(spec(model, tool), request().privateContext(true).build(), ignored -> {})
                        .await();
                assertEquals(Optional.of(RunFailure.EFFECT_RECORD_ERROR), result.failure());
                assertEquals(after ? 1 : 0, handlers.get());
                assertEquals(after ? 2 : 1, attempts.get());
                assertEquals(after ? 1 : 0, seen.size());
                var operation = new ToolEffect(result.runId(), 1, 1, "send", after ? RETURNED : NOT_STARTED,
                        result.effects().getFirst().idempotencyKey());
                assertEquals(List.of(operation), result.effects());
                if (after) {
                    assertEquals(seen.getFirst().idempotencyKey(), operation.idempotencyKey());
                }
                assertEquals(Session.empty(OWNER), memory.load(OWNER));
                assertFalse(result.toString().contains("private-"));
                model.assertExhausted();
            }
        }
    }

    @Test
    void nonfatalHostSignalErrorsBeforeAndAfterInvocationCannotLoseAnOperationOrTriggerAnotherStep() {
        for (boolean after : List.of(true, false)) {
            var signalFault = new AtomicBoolean();
            var seen = new ArrayList<ToolEffect>();
            var handlers = new AtomicInteger();
            var tool = sender((context, input) -> {
                handlers.incrementAndGet();
                signalFault.set(after);
                return "done";
            });
            var memory = new InMemorySessionStore();
            var model = ScriptedChatModel.of(CALL, ModelResponse.text("unexpected retry"));
            var input = request().cancellation(() -> {
                if (signalFault.getAndSet(false)) {
                    throw new AssertionError("private-signal");
                }
                return false;
            }).build();
            try (var runtime = AgentRuntime.builder().authorization(access -> true).sessionStore(memory)
                    .toolEffectRecorder((owner, effect) -> {
                        seen.add(effect);
                        if (effect.status() == PENDING && !after) {
                            signalFault.set(true);
                        }
                    }).build()) {
                var result = runtime.run(spec(model, tool), input);
                assertEquals(List.of(PENDING, after ? RETURNED : NOT_STARTED),
                        seen.stream().map(ToolEffect::status).toList());
                assertEquals(List.of(seen.getLast()), result.effects());
                assertEquals(Optional.of(RunFailure.MODEL_ERROR), result.failure());
                assertEquals(after ? 1 : 0, handlers.get());
                assertEquals(1, model.callCount());
                assertEquals(Session.empty(OWNER), memory.load(OWNER));
            }
        }
    }

    @Test
    void repeatingTheSameReservedPositionCannotInvokeTheHandlerTwice() {
        var handlers = new AtomicInteger();
        var tool = sender((context, input) -> {
            handlers.incrementAndGet();
            return "sent";
        });
        var spec = spec(ScriptedChatModel.of(), tool);
        var input = request().build();
        var run = new Run(spec, input, Session.empty(OWNER));
        var records = new ArrayList<ToolEffect>();
        var executor = new ToolExecutor(a -> true, a -> {}, List.of(), List.of(), 1,
                (owner, effect) -> records.add(effect));
        var snapshot = executor.discover(run);
        var call = CALL.toolCalls().getFirst();
        var first = snapshot.executeOne(run, 1, 1, 1, call);
        var second = snapshot.executeOne(run, 1, 1, 1, new ToolCall("new-id", "send", "{}"));
        assertEquals(new ToolResult.Success("sent"), first.result());
        assertInstanceOf(ToolResult.Failed.class, second.result());
        assertEquals(1, handlers.get());
        assertEquals(2, records.size());
        assertEquals(List.of(records.getLast()), run.state.effects.snapshot());
        assertEquals(RunFailure.EFFECT_RECORD_ERROR, run.state.effects.failure());
    }

    @Test
    void revocationOrCancellationDuringTheTerminalRecordWithholdsReturnedContent() {
        for (boolean cancel : List.of(false, true)) {
            var memory = new InMemorySessionStore();
            var traces = new InMemoryTraceStore(1);
            var allowed = new AtomicBoolean(true);
            var stopped = new AtomicBoolean();
            var seen = new ArrayList<ToolEffect>();
            var tool = sender((context, input) -> "secret-receipt");
            var model = cancel ? ScriptedChatModel.of(CALL) : ScriptedChatModel.of(CALL, ModelResponse.text("done"));
            try (var runtime = AgentRuntime.builder().authorization(a -> allowed.get()).sessionStore(memory)
                    .telemetry(Telemetry.recording(traces, (owner, field, value) -> value))
                    .toolEffectRecorder((key, effect) -> {
                        seen.add(effect);
                        if (effect.status() == RETURNED) {
                            allowed.set(cancel);
                            stopped.set(cancel);
                        }
                    }).build()) {
                var result = runtime.run(spec(model, tool), request().allowContentRecording(true)
                        .cancellation(stopped::get).build());
                assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.COMPLETED, result.status());
                assertEquals(List.of(PENDING, RETURNED), seen.stream().map(ToolEffect::status).toList());
                assertEquals(List.of(seen.getLast()), result.effects());
                var actual = result.steps().getFirst().toolResults().getFirst().result();
                assertEquals(cancel ? new ToolResult.Cancelled()
                        : new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED), actual);
                var trace = traces.find(OWNER, result.runId()).orElseThrow();
                assertFalse(TraceCodec.encode(trace).contains("secret-receipt"));
                if (cancel) {
                    assertEquals(Session.empty(OWNER), memory.load(OWNER));
                } else {
                    var denied = Message.toolResult("private-id", "TOOL_DENIED");
                    var sent = model.calls().getLast().request().messages();
                    assertEquals(denied, sent.getLast());
                    assertFalse(TranscriptCodec.encode(new Transcript(sent)).contains("secret-receipt"));
                    assertEquals(denied, memory.load(OWNER).transcript().entries().get(2));
                    assertFalse(TranscriptCodec.encode(memory.load(OWNER).transcript()).contains("secret-receipt"));
                }
                model.assertExhausted();
            }
        }
    }

    @Test
    void guardedFormattingCannotReadAfterRevocationOrPublishIfAnAccessorRevokes() {
        record Receipt(List<String> values) {}
        for (boolean beforeFormatting : List.of(true, false)) {
            var allowed = new AtomicBoolean(true);
            var reads = new AtomicInteger();
            var receipt = new Receipt(new java.util.AbstractList<>() {
                @Override
                public String get(int index) {
                    reads.incrementAndGet();
                    allowed.set(false);
                    return "secret";
                }

                @Override
                public int size() {
                    return 1;
                }
            });
            var tool = Tool.define("send", "send", Empty.class, Receipt.class, (host, ignored) -> receipt)
                    .withSideEffects();
            var model = ScriptedChatModel.of(CALL, ModelResponse.text("done"));
            try (var runtime = AgentRuntime.builder().authorization(a -> allowed.get())
                    .toolEffectRecorder((owner, effect) -> {
                        if (beforeFormatting && effect.status() == RETURNED) {
                            allowed.set(false);
                        }
                    }).build()) {
                var result = runtime.run(spec(model, tool), request().build());
                assertEquals(RETURNED, result.effects().getFirst().status());
                assertEquals(beforeFormatting, reads.get() == 0);
                assertEquals(new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED),
                        result.steps().getFirst().toolResults().getFirst().result());
                assertEquals(Message.toolResult("private-id", "TOOL_DENIED"),
                        model.calls().getLast().request().messages().getLast());
                model.assertExhausted();
            }
        }
    }

    private enum RecordScenario { CANCEL, CANCEL_AND_FAIL, FAIL }

    @Test
    void cancellationFromAnyRecorderUpdateSurvivesAnIndependentWriteFailure() {
        for (var at : ToolEffect.Status.values()) {
            for (var scenario : RecordScenario.values()) {
                boolean cancel = scenario != RecordScenario.FAIL;
                boolean writeFails = scenario != RecordScenario.CANCEL;
                var allowed = new AtomicBoolean(true);
                var stopped = new AtomicBoolean();
                var handlers = new AtomicInteger();
                var records = new ArrayList<ToolEffect>();
                var tool = sender((context, input) -> {
                    handlers.incrementAndGet();
                    if (at == UNKNOWN) {
                        throw new java.io.IOException("lost acknowledgment");
                    }
                    return "private-receipt";
                });
                var memory = new InMemorySessionStore();
                var model = ScriptedChatModel.of(CALL);
                try (var runtime = AgentRuntime.builder().authorization(access -> allowed.get()).sessionStore(memory)
                        .toolEffectRecorder((key, effect) -> {
                            records.add(effect);
                            if (at == NOT_STARTED) {
                                allowed.set(false);
                            }
                            if (effect.status() == at) {
                                stopped.set(cancel);
                                if (writeFails) {
                                    throw new java.io.IOException("private-write");
                                }
                            }
                        }).build()) {
                    var result = runtime.run(spec(model, tool), request().cancellation(stopped::get).build());
                    assertEquals(cancel, stopped.get());
                    assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.FAILED, result.status(), at + " " + scenario);
                    assertEquals(cancel ? Optional.empty() : Optional.of(RunFailure.EFFECT_RECORD_ERROR), result.failure());
                    assertEquals(at == RETURNED || at == UNKNOWN ? 1 : 0, handlers.get());
                    var status = at == PENDING ? NOT_STARTED : at;
                    assertEquals(List.of(records.getFirst().withStatus(status)), result.effects());
                    assertEquals(at == PENDING && writeFails ? List.of(PENDING) : List.of(PENDING, status),
                            records.stream().map(ToolEffect::status).toList());
                    assertEquals(Session.empty(OWNER), memory.load(OWNER));
                    assertEquals(1, model.callCount());
                    model.assertExhausted();
                }
            }
        }
    }
}
