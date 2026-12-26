package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.TokenUsage;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class SessionCommitTest {
    private static final RunIdentity ALICE = new RunIdentity("private-tenant", "private-alice");
    private static final SessionKey HOME = new SessionKey(ALICE, "bot", "home");
    private static final TokenUsage USAGE = new TokenUsage(7, 3);

    private static RunRequest.Builder request(String prompt) {
        return RunRequest.builder().identity(ALICE).sessionId("home").input(prompt);
    }

    private static AgentSpec.Builder agent(ScriptedChatModel model) {
        return AgentSpec.builder().name("bot").model(model);
    }

    private record Batch(SessionKey key, long version, List<Message> entries) {
        long append(SessionStore store) {
            return store.append(key, version, entries);
        }
    }

    private static SessionStore track(SessionStore storage, Function<Batch, Long> commit) {
        return new SessionStore() {
            @Override
            public Session load(SessionKey key) {
                return storage.load(key);
            }

            @Override
            public long append(SessionKey key, long version, List<Message> entries) {
                return commit.apply(new Batch(key, version, entries));
            }
        };
    }

    @Test
    void appendsOneImmutableBatchPerAnswerAndNeverDuplicatesHistoryOrInstructions() {
        var memory = new InMemorySessionStore();
        var batches = new ArrayList<Batch>();
        var store = track(memory, batch -> {
            batches.add(batch);
            return batch.append(memory);
        });
        var model = ScriptedChatModel.of(ModelResponse.text("first"), ModelResponse.text("second"));
        var spec = agent(model).instructions("trusted").build();
        try (var runtime = AgentRuntime.builder().sessionStore(store).build()) {
            assertEquals(RunStatus.COMPLETED, runtime.run(spec, request("one").build()).status());
            assertEquals(RunStatus.COMPLETED, runtime.run(spec, request("two").onText(t -> {}).build()).status());
        }
        var first = List.of(Message.user("one"), Message.assistant("first"));
        var second = List.of(Message.user("two"), Message.assistant("second"));
        assertEquals(List.of(new Batch(HOME, 0, first), new Batch(HOME, 1, second)), batches);
        assertThrows(UnsupportedOperationException.class, batches.getFirst().entries()::clear);
        assertSame(ALICE, batches.getLast().key().identity());
        assertEquals(List.of(Message.system("trusted"), first.getFirst(), first.getLast(), second.getFirst()),
                model.calls().getLast().request().messages());
        var transcript = new Transcript(List.of(first.getFirst(), first.getLast(), second.getFirst(), second.getLast()));
        assertEquals(new Session(HOME, 2, transcript), memory.load(HOME));
        model.assertExhausted();
    }

    @Test
    void confirmedAnswerPrecedesTheOnlySuccessfulTerminalAndRootTrace() {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var memory = new InMemorySessionStore();
        var store = track(memory, batch -> {
            entered.countDown();
            await(release);
            return batch.append(memory);
        });
        var traces = new InMemoryTraceStore(1);
        var events = new ArrayList<RunEvent>();
        var seenAtTerminal = new AtomicReference<Session>();
        var model = ScriptedChatModel.of(ModelResponse.text("ok"));
        try (var runtime = AgentRuntime.builder().sessionStore(store).telemetry(Telemetry.metadata(traces)).build()) {
            var handle = runtime.start(agent(model).build(), request("now").build(), event -> {
                events.add(event);
                if (event instanceof RunEvent.Terminal) {
                    seenAtTerminal.set(memory.load(HOME));
                }
            });
            try {
                await(entered);
                assertEquals(RunStatus.RUNNING, handle.status());
                assertTrue(traces.find(HOME, handle.runId()).isEmpty());
                assertTrue(events.stream().noneMatch(RunEvent.Terminal.class::isInstance));
                assertEquals(Session.empty(HOME), memory.load(HOME));
                assertFalse(handle.steer("late"));
                assertFalse(handle.cancel());
            } finally {
                release.countDown();
            }
            var result = handle.await();
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(new Session(HOME, 1, new Transcript(List.of(Message.user("now"), Message.assistant("ok")))),
                    seenAtTerminal.get());
            assertEquals(result.status(), traces.find(HOME, handle.runId()).orElseThrow().status());
            assertTerminal(result, events);
        }
    }

    @Test
    void staleVersionWrongReceiptAndStorageErrorsNeverReportSuccessOrReplay() {
        for (boolean streaming : List.of(false, true)) {
            for (boolean tracing : List.of(false, true)) {
                var conflict = new SessionConflictException();
                checkFailure(batch -> { throw conflict; }, RunFailure.SESSION_CONFLICT, conflict, streaming, tracing);
                var fault = new IllegalStateException("private-storage");
                checkFailure(batch -> { throw fault; }, RunFailure.SESSION_WRITE_ERROR, fault, streaming, tracing);
                var cancelled = new CancellationException("private-dependency");
                checkFailure(batch -> { throw cancelled; }, RunFailure.SESSION_WRITE_ERROR, cancelled, streaming, tracing);
                checkFailure(batch -> batch.version(), RunFailure.SESSION_WRITE_ERROR, null, streaming, tracing);
                checkFailure(batch -> batch.version() + 2, RunFailure.SESSION_WRITE_ERROR, null, streaming, tracing);
            }
        }
    }

    private static void checkFailure(Function<Batch, Long> write, RunFailure expected, RuntimeException detail,
                                     boolean streaming, boolean tracing) {
        var traces = new InMemoryTraceStore(1);
        var memory = new InMemorySessionStore();
        var writes = new AtomicInteger();
        var diagnostics = new ArrayList<RuntimeException>();
        var events = new ArrayList<RunEvent>();
        var text = new StringBuilder();
        var store = track(memory, batch -> {
            writes.incrementAndGet();
            return write.apply(batch);
        });
        record Empty() {}
        var handlers = new AtomicInteger();
        var tool = Tool.define("write", "private-tool", Empty.class, String.class, (context, input) -> {
            handlers.incrementAndGet();
            return "private-receipt";
        });
        var action = new ToolCall("private-call", "write", "{}");
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(action)).withUsage(USAGE),
                ModelResponse.text("private-answer").withUsage(USAGE));
        var request = request("private-input").onEvent(events::add);
        if (streaming) {
            request.onText(text::append);
        }
        try (var runtime = AgentRuntime.builder().sessionStore(store).authorization(access -> true)
                .telemetry(tracing ? Telemetry.metadata(traces) : Telemetry.off())
                .diagnostics((id, cause) -> diagnostics.add(cause)).build()) {
            var result = runtime.run(agent(model).tools(tool).build(), request.build());
            assertEquals(RunStatus.FAILED, result.status());
            assertEquals(Optional.of(expected), result.failure());
            assertEquals("private-answer", result.output());
            assertEquals(streaming ? result.output() : "", text.toString());
            assertEquals(Optional.of(USAGE.plus(USAGE)), result.usage());
            assertEquals(2, result.steps().size());
            assertEquals(2, model.callCount());
            assertEquals(1, handlers.get());
            assertEquals(1, writes.get());
            assertEquals(Message.toolResult(action.id(), "private-receipt"),
                    model.calls().getLast().request().messages().getLast());
            assertEquals(1, diagnostics.size());
            if (detail != null) {
                assertSame(detail, diagnostics.getFirst());
            }
            assertEquals(Session.empty(HOME), memory.load(HOME));
            assertTerminal(result, events);
            assertFalse((result.toString() + events).contains("private-"));
            var saved = traces.find(HOME, result.runId());
            assertEquals(tracing, saved.isPresent());
            saved.ifPresent(trace -> {
                assertEquals(result.failure(), trace.failure());
                assertEquals(result.usage(), trace.usage());
                assertEquals(TraceSpan.Outcome.ERROR, trace.spans().getFirst().outcome());
                assertEquals(4, trace.spans().size());
                assertTrue(trace.spans().stream().skip(1).allMatch(span -> span.outcome() == TraceSpan.Outcome.OK));
                assertEquals(trace, TraceCodec.decode(TraceCodec.encode(trace)));
                assertFalse(TraceCodec.encode(trace).contains("private-"));
            });
            model.assertExhausted();
        }
    }

    private static void assertTerminal(RunResult result, List<RunEvent> events) {
        assertEquals(List.of(new RunEvent.Terminal(result.runId(), result.status(), result.steps().size())),
                events.stream().filter(RunEvent.Terminal.class::isInstance).toList());
        assertInstanceOf(RunEvent.Terminal.class, events.getLast());
        assertTrue(events.stream().allMatch(e -> result.runId().equals(e.runId())));
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    @Test
    void twoAnswersBasedOnTheSameVersionHaveOneWinnerAndNoImplicitRetry() {
        var memory = new InMemorySessionStore();
        var writes = new AtomicInteger();
        var barrier = new CountDownLatch(2);
        var store = track(memory, batch -> {
            writes.incrementAndGet();
            barrier.countDown();
            await(barrier);
            return batch.append(memory);
        });
        var traces = new InMemoryTraceStore(2);
        Function<ScriptedChatModel.Call, ModelResponse> reply = call ->
                ModelResponse.text("reply-" + call.request().messages().getLast().text()).withUsage(USAGE);
        var model = ScriptedChatModel.builder().respond(reply).respond(reply).build();
        var spec = agent(model).build();
        try (var runtime = AgentRuntime.builder().sessionStore(store).telemetry(Telemetry.metadata(traces)).build()) {
            var leftEvents = new ArrayList<RunEvent>();
            var rightEvents = new ArrayList<RunEvent>();
            var left = runtime.start(spec, request("one").build(), leftEvents::add);
            var right = runtime.start(spec, request("two").onText(t -> {}).build(), rightEvents::add);
            var a = left.await();
            var b = right.await();
            assertTerminal(a, leftEvents);
            assertTerminal(b, rightEvents);
            assertNotEquals(a.runId(), b.runId());
            assertEquals("reply-one", a.output());
            assertEquals("reply-two", b.output());
            boolean firstWon = a.status() == RunStatus.COMPLETED;
            var winner = firstWon ? a : b;
            var loser = firstWon ? b : a;
            assertEquals(RunStatus.COMPLETED, winner.status());
            assertEquals(RunStatus.FAILED, loser.status());
            assertEquals(Optional.of(RunFailure.SESSION_CONFLICT), loser.failure());
            assertEquals(Optional.of(USAGE), loser.usage());
            assertEquals(1, loser.steps().size());
            for (var result : List.of(a, b)) {
                var trace = traces.find(HOME, result.runId()).orElseThrow();
                assertEquals(result.status(), trace.status());
                assertEquals(result.failure(), trace.failure());
            }
            var expected = new Transcript(List.of(Message.user(firstWon ? "one" : "two"),
                    Message.assistant(winner.output())));
            assertEquals(new Session(HOME, 1, expected), memory.load(HOME));
            assertEquals(2, writes.get());
            model.assertExhausted();
        }
    }

    @Test
    void commitKeepsOriginalOrderedActionsAndSteeringButExcludesWorkingPromptsThinkingAndNotices() {
        record Empty() {}
        var calls = List.of(new ToolCall("a", "work", "{ }"), new ToolCall("b", "guide", "{}"));
        var tool = Tool.define("work", "worker", Empty.class, String.class, (c, i) -> "worked");
        var skill = Skill.of("guide", "guide", () -> "private-skill");
        var first = new ModelResponse("", "private-thinking", calls, StopReason.TOOL_CALLS, Optional.of(USAGE));
        var model = ScriptedChatModel.of(first, ModelResponse.text("done"), ModelResponse.text("followup"));
        var spec = agent(model).instructions("private-system").maxSteps(1).graceTurns(1)
                .tools(tool).skills(skill).build();
        var memory = new InMemorySessionStore();
        var queued = new AtomicReference<Runnable>();
        var handle = new AtomicReference<RunHandle>();
        var accepted = new AtomicReference<Boolean>();
        var notices = new ArrayList<RunNotice>();
        try (var runtime = AgentRuntime.builder().sessionStore(memory).executor(queued::set).maxParallelTools(2)
                .authorization(access -> true).build()) {
            var input = request("start").notice("status", "private-notice").onNotice(notices::add).build();
            handle.set(runtime.start(spec, input, event -> {
                if (event instanceof RunEvent.StepFinished step && step.number() == 1) {
                    accepted.set(handle.get().steer("update"));
                }
            }));
            queued.get().run();
            var result = handle.get().await();
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(Boolean.TRUE, accepted.get());
            assertEquals(1, notices.size());
            var batch = List.of(input.input(), first.asMessage(), Message.toolResult("a", "worked"),
                    Message.toolResult("b", "Skill guide 已加载"), Message.user("update"), Message.assistant("done"));
            assertEquals(new Session(HOME, 1, new Transcript(batch)), memory.load(HOME));
            var working = model.calls().getLast().request().messages();
            assertEquals(Message.system("private-skill"), working.get(5));
            assertEquals(Message.user("update"), working.get(6));
            assertTrue(working.getLast().text().contains("收尾"));
            assertEquals(RunStatus.COMPLETED, runtime.run(spec, request("next").build()).status());
            var restored = new ArrayList<>(batch);
            restored.addFirst(Message.system("private-system"));
            restored.add(Message.user("next"));
            assertEquals(restored, model.calls().getLast().request().messages());
            assertEquals(2, memory.load(HOME).version());
            assertEquals(8, memory.load(HOME).transcript().entries().size());
            model.assertExhausted();
        }
    }

    @Test
    void steeringAfterAStopDefersTheEntireCommitUntilTheNewAnswer() {
        var memory = new InMemorySessionStore();
        var model = ScriptedChatModel.builder().reply(ModelResponse.text("tentative")).respond(call -> {
            assertEquals(Session.empty(HOME), memory.load(HOME));
            return ModelResponse.text("final");
        }).build();
        var command = new AtomicReference<Runnable>();
        var handle = new AtomicReference<RunHandle>();
        try (var runtime = AgentRuntime.builder().executor(command::set).sessionStore(memory).build()) {
            handle.set(runtime.start(agent(model).build(), request("one").build(), event -> {
                if (event instanceof RunEvent.StepFinished step && step.number() == 1) {
                    handle.get().steer("two");
                }
            }));
            command.get().run();
            assertEquals("final", handle.get().await().output());
            assertEquals(new Session(HOME, 1, new Transcript(List.of(Message.user("one"),
                    Message.assistant("tentative"), Message.user("two"), Message.assistant("final")))),
                    memory.load(HOME));
        }
    }

    @Test
    void aNewRecordingPermissionDoesNotAuthorizePastPrivateUserAndAssistantMessages() {
        var memory = new InMemorySessionStore();
        var traces = new InMemoryTraceStore(2);
        var seen = new ArrayList<String>();
        var telemetry = Telemetry.recording(traces, (owner, field, raw) -> {
            seen.add(raw);
            return raw;
        });
        var model = ScriptedChatModel.of(ModelResponse.text("previous-secret-answer"), ModelResponse.text("new"));
        var spec = agent(model).instructions("current-system").build();
        try (var runtime = AgentRuntime.builder().sessionStore(memory).telemetry(telemetry).build()) {
            var old = request("previous-secret-question").privateContext(true).allowContentRecording(true).build();
            assertEquals(RunStatus.COMPLETED, runtime.run(spec, old).status());
            assertTrue(seen.isEmpty());
            String input = "new-question";
            var result = runtime.run(spec, request(input).allowContentRecording(true).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            var trace = traces.find(HOME, result.runId()).orElseThrow();
            assertEquals(4L, trace.spans().getLast().attributes().get("messageCount"));
            assertEquals(List.of(Message.system("current-system"), old.input(),
                    Message.assistant("previous-secret-answer"), Message.user(input)),
                    model.calls().getLast().request().messages());
            assertEquals(List.of("current-system", input, "new"), seen);
            assertFalse(TraceCodec.encode(trace).contains("previous-secret"));
        }
    }

    @Test
    void noInterruptedFailedOrLimitedRunCommitsAnIncompleteTail() {
        var calls = ModelResponse.tools(List.of(new ToolCall("one", "unknown", "{}")));
        var incomplete = new ModelResponse("partial", "", List.of(), StopReason.LENGTH, Optional.of(USAGE));
        var memory = new InMemorySessionStore();
        var attempts = new AtomicInteger();
        var store = track(memory, batch -> {
            attempts.incrementAndGet();
            return batch.append(memory);
        });
        var model = ScriptedChatModel.builder().reply(calls).reply(calls).reply(incomplete)
                .fail(() -> new IllegalStateException("private-model")).reply(ModelResponse.text("late")).build();
        var spec = agent(model).build();
        try (var runtime = AgentRuntime.builder().sessionStore(store).build()) {
            assertEquals(RunStatus.BUDGET_EXCEEDED, runtime.run(spec, request("a").modelCallBudget(1).build()).status());
            var shortSpec = agent(model).maxSteps(1).graceTurns(0).build();
            assertEquals(RunStatus.STEP_LIMIT_REACHED, runtime.run(shortSpec, request("b").build()).status());
            assertEquals(Optional.of(RunFailure.INCOMPLETE_RESPONSE),
                    runtime.run(spec, request("c").build()).failure());
            assertEquals(Optional.of(RunFailure.MODEL_ERROR), runtime.run(spec, request("d").build()).failure());
            var stop = new java.util.concurrent.atomic.AtomicBoolean();
            var input = request("e").cancellation(stop::get).onEvent(event -> {
                if (event instanceof RunEvent.StepFinished) {
                    stop.set(true);
                }
            }).build();
            assertEquals(RunStatus.CANCELLED, runtime.run(spec, input).status());
            model.assertExhausted();
            assertEquals(0, attempts.get());
            assertEquals(Session.empty(HOME), memory.load(HOME));
        }
    }

    @Test
    void uncertainOutcomeAfterExternalCommitDoesNotReplayEvenOnANonfatalError() {
        var memory = new InMemorySessionStore();
        var attempts = new AtomicInteger();
        var diagnostics = new ArrayList<RuntimeException>();
        var store = track(memory, batch -> {
            attempts.incrementAndGet();
            batch.append(memory);
            throw new java.io.IOError(new java.io.IOException("private-receipt"));
        });
        var events = new ArrayList<RunEvent>();
        var model = ScriptedChatModel.of(ModelResponse.text("answer"));
        try (var runtime = AgentRuntime.builder().sessionStore(store)
                .diagnostics((id, problem) -> diagnostics.add(problem)).build()) {
            var result = runtime.start(agent(model).build(), request("now").privateContext(true).build(),
                    events::add).await();
            assertEquals(Optional.of(RunFailure.SESSION_WRITE_ERROR), result.failure());
            assertEquals(1, memory.load(HOME).version());
            assertEquals(1, attempts.get());
            assertEquals(List.of(Message.user("now"), Message.assistant("answer")),
                    memory.load(HOME).transcript().entries());
            assertTrue(diagnostics.isEmpty());
            assertFalse((events.toString() + result).contains("private-"));
            assertTerminal(result, events);
            model.assertExhausted();
        }
    }

    @Test
    void clearingWhileTheModelIsRunningRejectsTheOldBatchEvenWhenHistoryWasEmpty() {
        var memory = new InMemorySessionStore();
        var model = ScriptedChatModel.builder().respond(call -> {
            memory.clear(HOME, 0);
            return ModelResponse.text("answer");
        }).build();
        try (var runtime = AgentRuntime.builder().sessionStore(memory).build()) {
            var result = runtime.run(agent(model).build(), request("now").build());
            assertEquals(Optional.of(RunFailure.SESSION_CONFLICT), result.failure());
            assertEquals(new Session(HOME, 1, new Transcript(List.of())), memory.load(HOME));
            model.assertExhausted();
        }
    }

    @Test
    void exhaustedVersionCannotWrapOrStartAnOperationThatCouldNeverCommit() {
        var writes = new AtomicInteger();
        var store = new SessionStore() {
            @Override
            public Session load(SessionKey key) {
                return new Session(key, Long.MAX_VALUE, new Transcript(List.of()));
            }

            @Override
            public long append(SessionKey key, long version, List<Message> entries) {
                writes.incrementAndGet();
                return Long.MIN_VALUE;
            }
        };
        var model = ScriptedChatModel.of();
        try (var runtime = AgentRuntime.builder().sessionStore(store).build()) {
            var result = runtime.run(agent(model).build(), request("now").build());
            assertEquals(Optional.of(RunFailure.SESSION_WRITE_ERROR), result.failure());
            assertEquals(0, writes.get());
            assertEquals(0, model.callCount());
        }
    }
}
