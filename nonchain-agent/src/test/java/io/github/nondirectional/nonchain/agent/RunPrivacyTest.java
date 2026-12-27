package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.agent.TraceFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class RunPrivacyTest {
    @Test
    void onlyTheExplicitThinkingSinkGetsThinkingDeltasAndTheyAreNeverExported() {
        for (boolean allow : List.of(false, true)) {
            var store = new InMemoryTraceStore(1);
            var text = new StringBuilder();
            var thoughts = new StringBuilder();
            var events = new ArrayList<RunEvent>();
            var notices = new ArrayList<RunNotice>();
            var request = input().allowContentRecording(true).onText(text::append)
                    .notice("private-kind", "private-notice").onNotice(notices::add);
            if (allow) {
                request.onThinking(thoughts::append);
            }
            var model = ScriptedChatModel.of(DONE);
            var spec = spec(model);
            var runtime = AgentRuntime.builder().telemetry(Telemetry.recording(store, (o, f, raw) -> raw)).build();
            var snapshot = request.build();
            var handle = runtime.start(spec, snapshot, events::add);
            var result = handle.await();
            assertEquals("sensitive-answer", text.toString());
            assertEquals(allow ? "sensitive-thinking" : "", thoughts.toString());
            assertEquals(1, notices.size());
            var replay = new ArrayList<RunEvent>();
            handle.subscribe(replay::add);
            assertEquals(events, replay);
            assertFalse(replay.toString().contains("sensitive-"));
            var trace = store.find(SessionKey.of(spec, snapshot), result.runId()).orElseThrow();
            var encoded = TraceCodec.encode(trace);
            assertTrue(encoded.contains("sensitive-answer"));
            assertFalse(encoded.contains("sensitive-thinking"));
            assertFalse(encoded.contains("sensitive-session"));
            assertFalse(encoded.contains("sensitive-agent"));
            assertFalse(encoded.contains("private-"));
        }
    }

    @Test
    void separateThinkingSinkCanStreamWithoutATextSink() {
        var thoughts = new StringBuilder();
        var model = ScriptedChatModel.of(DONE);
        var result = AgentRuntime.builder().build().run(spec(model), input().onThinking(thoughts::append).build());
        assertEquals(DONE.thinking(), thoughts.toString());
        assertEquals(DONE.text(), result.output());
        assertTrue(model.calls().getFirst().streaming());
    }

    @Test
    void contentRequiresBothAuthorizationsAndPrivateContextAlwaysWins() {
        for (boolean configured : List.of(false, true)) {
            for (boolean approved : List.of(false, true)) {
                for (boolean privateRun : List.of(false, true)) {
                    var store = new InMemoryTraceStore(1);
                    var inspected = new ArrayList<TracePolicy.Field>();
                    var request = input().allowContentRecording(approved).privateContext(privateRun).build();
                    var events = new ArrayList<SessionKey>();
                    var telemetry = configured ? Telemetry.recording(store, (owner, field, value) -> {
                        events.add(owner);
                        inspected.add(field);
                        return "masked-" + field.name();
                    }) : Telemetry.metadata(store);
                    var run = run(ScriptedChatModel.of(MORE, DONE), request, telemetry);
                    var result = execute(run, success());
                    assertEquals(RunStatus.COMPLETED, result.status());
                    assertEquals("sensitive-answer", result.output());
                    var trace = store.find(run.session.key(), run.id).orElseThrow();
                    var encoded = TraceCodec.encode(trace);
                    boolean allowed = configured && approved && !privateRun;
                    assertEquals(allowed, !inspected.isEmpty());
                    assertEquals(allowed, encoded.contains("masked-"));
                    assertFalse(encoded.contains("sensitive-"));
                    assertTrue(events.stream().allMatch(run.session.key()::equals));
                    if (allowed) {
                        for (var field : TracePolicy.Field.values()) {
                            assertTrue(inspected.contains(field), field.name());
                            assertTrue(encoded.contains("masked-" + field.name()), field.name());
                        }
                    }
                    assertEquals(trace, TraceCodec.decode(encoded));
                }
            }
        }
    }

    @Test
    void toolResultCannotReappearAsUserTextAndHiddenToolArgumentsNeverReachThePolicy() {
        var store = new InMemoryTraceStore(2);
        var fields = new ArrayList<TracePolicy.Field>();
        var telemetry = Telemetry.recording(store, (owner, field, value) -> {
            fields.add(field);
            return switch (field) {
                case TOOL_RESULT, TOOL_ARGUMENTS, TOOL_NAME -> null;
                default -> value;
            };
        });
        for (boolean allowed : List.of(false, true)) {
            fields.clear();
            var run = run(ScriptedChatModel.of(MORE, DONE), input().allowContentRecording(true).build(), telemetry);
            var result = execute(run, allowed ? success() : ToolDispatcher.NONE);
            var trace = store.find(run.session.key(), result.runId()).orElseThrow();
            var encoded = TraceCodec.encode(trace);
            assertEquals(allowed, fields.contains(TracePolicy.Field.TOOL_ARGUMENTS));
            assertEquals(allowed, fields.contains(TracePolicy.Field.TOOL_RESULT));
            assertFalse(encoded.contains("sensitive-arguments"));
            assertFalse(encoded.contains("sensitive-id"));
            assertFalse(encoded.contains("sensitive-value"));
            assertFalse(encoded.contains("sensitive-thinking"));
            assertTrue(encoded.contains("sensitive-input"));
        }
    }

    @Test
    void aLaterRedactionFailureRemovesAllPreviouslyCapturedContent() {
        var store = new InMemoryTraceStore(1);
        var telemetry = Telemetry.recording(store, (owner, field, value) -> {
            if (field == TracePolicy.Field.TOOL_RESULT) {
                throw new IllegalStateException("sensitive-policy");
            }
            return value;
        });
        var run = run(ScriptedChatModel.of(MORE, DONE), input().allowContentRecording(true).build(), telemetry);
        var result = execute(run, success());
        var trace = store.find(run.session.key(), result.runId()).orElseThrow();
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals(24, result.usage().orElseThrow().totalTokens());
        assertFalse(TraceCodec.encode(trace).contains("sensitive-"));
        assertFalse(trace.spans().get(1).attributes().containsKey("messages"));
    }

    @Test
    void failingStorageCannotChangeCompletionOrExposeExceptions() {
        var writes = new AtomicInteger();
        TraceStore broken = new TraceStore() {
            public void save(SessionKey key, RunTrace trace) {
                writes.incrementAndGet();
                throw new IllegalStateException("sensitive-store");
            }

            public Optional<RunTrace> find(SessionKey key, RunId id) {
                throw new AssertionError("Unexpected read");
            }
        };
        var model = ScriptedChatModel.of(DONE);
        var runtime = AgentRuntime.builder().telemetry(Telemetry.metadata(broken)).build();
        var events = new ArrayList<RunEvent>();
        var result = runtime.start(spec(model), input().build(), events::add).await();
        assertEquals(1, writes.get());
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals(DONE.text(), result.output());
        assertEquals(DONE.usage(), result.usage());
        assertFalse(events.toString().contains("sensitive-"));
    }

    @Test
    void adapterRoleNormalizationCannotReclassifyInstructionsAsRecordableUserText() {
        for (boolean streaming : List.of(false, true)) {
            var model = new AbstractChatModel(new ModelConfig("fixture",
                    ModelCapabilities.unknown(ModelCapabilities.Feature.STREAMING))) {
                @Override
                protected List<Message> normalizeMessages(List<Message> messages) {
                    if (messages.size() == 1) {
                        return messages;
                    }
                    return List.of(Message.user(messages.getFirst().text() + " " + messages.getLast().text()
                            + " adapter-only"));
                }

                @Override
                protected ModelResponse doGenerate(ModelRequest request) {
                    assertEquals(List.of(Message.user("sensitive-system sensitive-input adapter-only")),
                            request.messages());
                    return DONE;
                }

                @Override
                protected ModelResponse doStream(ModelRequest request, Consumer<ModelDelta> listener) {
                    return doGenerate(request);
                }
            };
            var store = new InMemoryTraceStore(1);
            var users = new ArrayList<String>();
            var telemetry = Telemetry.recording(store, (owner, field, raw) -> {
                if (field == TracePolicy.Field.USER) {
                    users.add(raw);
                    return raw;
                }
                return null;
            });
            var request = input().allowContentRecording(true);
            if (streaming) {
                request.onText(ignored -> {});
            }
            var run = run(model, request.build(), telemetry);
            var result = execute(run, ToolDispatcher.NONE);
            assertEquals(RunStatus.COMPLETED, result.status());
            var trace = store.find(run.session.key(), run.id).orElseThrow();
            var encoded = TraceCodec.encode(trace);
            assertEquals(List.of("sensitive-input"), users);
            assertEquals(1L, trace.spans().getLast().attributes().get("messageCount"));
            assertTrue(encoded.contains("sensitive-input"));
            assertFalse(encoded.contains("sensitive-system"));
            assertFalse(encoded.contains("adapter-only"));
        }
    }

    @Test
    void oversizedRedactionDropsAllContentAndPreservesTheMetadataTree() {
        var store = new InMemoryTraceStore(1);
        var telemetry = Telemetry.recording(store, (owner, field, value) ->
                field == TracePolicy.Field.ANSWER ? "x".repeat(20_000_001) : value);
        var runtime = AgentRuntime.builder().telemetry(telemetry).build();
        var spec = spec(ScriptedChatModel.of(DONE));
        var request = input().allowContentRecording(true).build();
        var events = new ArrayList<RunEvent>();
        var result = runtime.start(spec, request, events::add).await();
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals(DONE.text(), result.output());
        assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
        var trace = store.find(SessionKey.of(spec, request), result.runId()).orElseThrow();
        assertEquals(2, trace.spans().size());
        var metadata = trace.spans().getLast().attributes();
        assertEquals("STOP", metadata.get("stopReason"));
        assertFalse(metadata.containsKey("messages"));
        assertFalse(metadata.containsKey("answer"));
        assertEquals(trace, TraceCodec.decode(TraceCodec.encode(trace)));
    }

    @Test
    void privateBudgetAndParallelFailuresDoNotExposeRawExceptionsToAnyObserver() {
        for (var stage : List.of("load", "estimate", "model", "before", "after")) {
            checkPrivateFailure(stage);
        }
    }

    private static void checkPrivateFailure(String stage) {
        record Empty() {}
        var events = new ArrayList<RunEvent>();
        var traces = new InMemoryTraceStore(1);
        var observations = new AtomicInteger();
        var actions = new AtomicInteger();
        var thrown = new AtomicInteger();
        var error = new IllegalStateException("sensitive-failure", new IllegalArgumentException("sensitive-cause"));
        error.addSuppressed(new IllegalStateException("sensitive-suppressed"));
        var read = Tool.define("read", "read", Empty.class, String.class, (ctx, args) -> {
            actions.incrementAndGet();
            return "sensitive-result";
        });
        boolean tools = stage.equals("before") || stage.equals("after");
        var script = ScriptedChatModel.builder();
        if (tools) {
            script.reply(ModelResponse.tools(List.of(new ToolCall("a", "read", "{}"), new ToolCall("b", "read", "{}"))))
                    .reply(ModelResponse.text("safe"));
        } else if (stage.equals("model")) {
            script.fail(() -> error);
        }
        var model = script.build();
        var spec = AgentSpec.builder().name("bot").model(model).tools(read).build();
        var request = input().allowContentRecording(true).onEvent(events::add).onText(ignored -> {}).build();
        try (var app = AgentRuntime.builder().contextProvider(ctx -> {
            if (stage.equals("load")) {
                throw error;
            }
            return ContextSnapshot.of("trusted", List.of("sensitive-data"));
        }).tokenBudget(TokenBudget.reserveOutput(10, (active, settings, r, s) -> {
            if (stage.equals("estimate")) {
                throw error;
            }
            return 1;
        })).maxParallelTools(2).authorization(access -> true).beforeToolCall(access -> {
            if (stage.equals("before")) {
                thrown.incrementAndGet();
                throw error;
            }
            return true;
        }).afterToolCall((access, result) -> {
            if (stage.equals("after")) {
                thrown.incrementAndGet();
                throw error;
            }
            return result;
        }).telemetry(Telemetry.recording(traces, (owner, field, value) -> {
            observations.incrementAndGet();
            return value;
        })).diagnostics((id, failure) -> observations.incrementAndGet()).build()) {
            var result = app.start(spec, request, e -> {}).await();
            if (tools) {
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(2, thrown.get());
                assertEquals("safe", result.output());
                assertEquals(List.of(new ToolAction("a", new ToolResult.Failed()),
                        new ToolAction("b", new ToolResult.Failed())), result.steps().getFirst().toolResults());
                assertEquals(List.of(Message.toolResult("a", "TOOL_FAILED"), Message.toolResult("b", "TOOL_FAILED")),
                        model.calls().getLast().request().messages().stream()
                                .filter(m -> m.role() == Message.Role.TOOL).toList());
            } else {
                var failure = switch (stage) {
                    case "load" -> RunFailure.CONTEXT_LOAD_ERROR;
                    case "estimate" -> RunFailure.TOKEN_ESTIMATE_FAILED;
                    default -> RunFailure.MODEL_ERROR;
                };
                assertEquals(Optional.of(failure), result.failure());
            }
            assertEquals(stage.equals("after") ? 2 : 0, actions.get());
            assertEquals(0, observations.get());
            var trace = traces.find(SessionKey.of(spec, request), result.runId()).orElseThrow();
            assertEquals(result.failure(), trace.failure());
            assertEquals(new RunEvent.Terminal(result.runId(), result.status(), result.steps().size()), events.getLast());
            assertFalse((TraceCodec.encode(trace) + events + result).contains("sensitive-"));
            model.assertExhausted();
        }
    }
}
