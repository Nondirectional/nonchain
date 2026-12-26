package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class RunHandleTest {
    @Test
    void replaysThroughTerminalAndDetachesAnUnsubscribedListener() {
        var control = new RunControl();
        var handle = new RunHandle(control);
        var id = handle.runId();
        assertEquals(RunStatus.PENDING, handle.status());
        assertThrows(NullPointerException.class, () -> handle.subscribe(null));
        assertThrows(IllegalArgumentException.class, () -> handle.steer(" "));
        control.begin();
        assertEquals(RunStatus.RUNNING, handle.status());
        assertThrows(IllegalStateException.class, handle::await);
        var early = new ArrayList<RunEvent>();
        var later = new ArrayList<RunEvent>();
        handle.subscribe(event -> { throw new IllegalStateException("isolated"); });
        var subscription = handle.subscribe(early::add);
        var start = new RunEvent.Started(id);
        var progress = new RunEvent.StepStarted(id, 1);
        control.events.publish(start);
        handle.subscribe(later::add);
        subscription.close();
        subscription.close();
        control.events.publish(progress);
        assertTrue(handle.steer("follow up"));
        assertFalse(control.acceptAnswer());
        assertEquals(List.of("follow up"), control.beginStep());
        assertTrue(handle.cancel());
        assertFalse(handle.cancel());
        assertTrue(control.closeControls());
        var result = new RunResult(id, RunStatus.CANCELLED, "", List.of(), Optional.empty(),
                OptionalLong.empty(), Optional.empty());
        var fromCallback = new AtomicReference<RunResult>();
        handle.subscribe(event -> {
            if (event instanceof RunEvent.Terminal) {
                fromCallback.set(handle.await());
            }
        });
        control.complete(result, null);
        var replay = new ArrayList<RunEvent>();
        handle.subscribe(replay::add);
        assertEquals(List.of(start), early);
        assertEquals(List.of(start, progress, new RunEvent.Terminal(id, RunStatus.CANCELLED, 0)), later);
        assertEquals(later, replay);
        assertSame(result, handle.await());
        assertSame(result, fromCallback.get());
        assertFalse(handle.steer("too late"));
        assertFalse(handle.cancel());
        assertThrows(IllegalStateException.class, () -> control.events.publish(progress));
    }

    private static RunRequest.Builder request(String user) {
        return RunRequest.builder().identity(new RunIdentity("tenant", user)).sessionId("home").input(user);
    }

    private static AgentSpec agent(ChatModel model) {
        return AgentSpec.builder().name("shared").model(model).maxSteps(3).graceTurns(0).build();
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            if (!latch.await(4, TimeUnit.SECONDS)) {
                throw new AssertionError("Timed out waiting for test barrier");
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    private static void checkProgress(RunHandle handle, RunResult result, List<RunEvent> events) {
        assertEquals(handle.runId(), result.runId());
        assertEquals(result.status(), handle.status());
        assertEquals(new RunEvent.Started(handle.runId()), events.getFirst());
        assertEquals(new RunEvent.Terminal(handle.runId(), result.status(), result.steps().size()), events.getLast());
        assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
        assertEquals(1, events.stream().filter(RunEvent.Started.class::isInstance).count());
        assertTrue(events.stream().allMatch(event -> event.runId().equals(handle.runId())));
        assertSame(result, handle.await());
        var replay = new ArrayList<RunEvent>();
        handle.subscribe(replay::add);
        assertEquals(events, replay);
        assertFalse(handle.steer("late"));
        assertFalse(handle.cancel());
    }

    @Test
    void immediateCompletionIncludesFirstAndLastEventsAndDoesNotInheritCallerState() {
        var inherited = new InheritableThreadLocal<String>();
        inherited.set("secret");
        try {
            var model = ScriptedChatModel.builder()
                    .config(new ModelConfig("non-streaming", ModelCapabilities.unknown()))
                    .respond(call -> ModelResponse.text(Thread.currentThread().isVirtual() + "-" + inherited.get()))
                    .build();
            var events = new ArrayList<RunEvent>();
            Consumer<RunEvent> listener = events::add;
            var input = request("alice").onEvent(listener).build();
            var handle = AgentRuntime.builder().build().start(agent(model), input, listener);
            var result = handle.await();
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals("true-null", result.output());
            checkProgress(handle, result, events);
            assertFalse(model.calls().getFirst().streaming());
            model.assertExhausted();
        } finally {
            inherited.remove();
        }
    }

    @Test
    void steeringDuringAnAnswerIsDeliveredBeforeNormalCompletionInBothModes() {
        for (boolean streaming : List.of(false, true)) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var model = ScriptedChatModel.builder().respond(call -> {
                entered.countDown();
                waitFor(release);
                return ModelResponse.text("first");
            }).reply(ModelResponse.text("revised")).build();
            var events = new ArrayList<RunEvent>();
            var chunks = new StringBuilder();
            var input = request("alice");
            if (streaming) {
                input.onText(chunks::append);
            }
            var handle = AgentRuntime.builder().build().start(agent(model), input.build(), events::add);
            waitFor(entered);
            assertEquals(RunStatus.RUNNING, handle.status());
            assertTrue(handle.steer("first update"));
            assertTrue(handle.steer("second update"));
            release.countDown();
            var result = handle.await();
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals("revised", result.output());
            assertEquals(streaming ? "firstrevised" : "", chunks.toString());
            assertEquals(List.of(Message.user("alice"), Message.assistant("first"),
                    Message.user("first update"), Message.user("second update")),
                    model.calls().getLast().request().messages());
            assertTrue(model.calls().stream().allMatch(c -> c.streaming() == streaming));
            checkProgress(handle, result, events);
            model.assertExhausted();
        }
    }

    @Test
    void steeringFollowsTheWholeToolGroupAndCannotBypassBudgetOrStepLimit() {
        for (var expected : List.of(RunStatus.COMPLETED, RunStatus.BUDGET_EXCEEDED, RunStatus.STEP_LIMIT_REACHED)) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var tools = ModelResponse.tools(List.of(new ToolCall("b", "missing", "{}"),
                    new ToolCall("a", "missing", "{}")));
            var script = ScriptedChatModel.builder().respond(call -> {
                entered.countDown();
                waitFor(release);
                return tools;
            });
            if (expected == RunStatus.COMPLETED) {
                script.reply(ModelResponse.text("done"));
            }
            var model = script.build();
            var spec = AgentSpec.builder().name("owner").model(model).graceTurns(0)
                    .maxSteps(expected == RunStatus.STEP_LIMIT_REACHED ? 1 : 2).build();
            var request = request("alice").modelCallBudget(expected == RunStatus.BUDGET_EXCEEDED ? 1 : 2).build();
            var events = new ArrayList<RunEvent>();
            var handle = AgentRuntime.builder().build().start(spec, request, events::add);
            waitFor(entered);
            assertTrue(handle.steer("new instruction"));
            release.countDown();
            var result = handle.await();
            assertEquals(expected, result.status());
            if (expected == RunStatus.COMPLETED) {
                assertEquals(List.of(Message.user("alice"), tools.asMessage(),
                        Message.toolResult("b", "TOOL_NOT_AVAILABLE"), Message.toolResult("a", "TOOL_NOT_AVAILABLE"),
                        Message.user("new instruction")), model.calls().getLast().request().messages());
            }
            checkProgress(handle, result, events);
            model.assertExhausted();
        }
    }

    @Test
    void cancellationDuringGenerationIsLiveAndNeverStartsTheNextStep() {
        for (boolean streaming : List.of(false, true)) {
            for (boolean external : List.of(false, true)) {
                var entered = new CountDownLatch(1);
                var release = new CountDownLatch(1);
                var model = ScriptedChatModel.builder().respond(call -> {
                    entered.countDown();
                    waitFor(release);
                    return ModelResponse.tools(List.of(new ToolCall("t", "act", "{}")));
                }).build();
                var signal = new AtomicBoolean();
                var input = request("alice").cancellation(signal::get);
                if (streaming) {
                    input.onText(ignored -> {});
                }
                var events = new ArrayList<RunEvent>();
                var handle = AgentRuntime.builder().build().start(agent(model), input.build(), events::add);
                waitFor(entered);
                if (external) {
                    signal.set(true);
                } else {
                    assertTrue(handle.cancel());
                    assertFalse(handle.cancel());
                    assertFalse(handle.steer("after cancellation"));
                    assertFalse(signal.get());
                }
                assertTrue(model.calls().getFirst().request().cancellation().isCancelled());
                release.countDown();
                var result = handle.await();
                assertEquals(RunStatus.CANCELLED, result.status());
                assertEquals(1, events.stream().filter(RunEvent.StepStarted.class::isInstance).count());
                checkProgress(handle, result, events);
                model.assertExhausted();
            }
        }
    }

    @Test
    void cancellingFromTheStartBoundaryMakesZeroModelCallsAndNoStep() {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var model = ScriptedChatModel.of();
        var events = new ArrayList<RunEvent>();
        var handle = AgentRuntime.builder().build().start(agent(model), request("alice").build(), event -> {
            events.add(event);
            if (event instanceof RunEvent.Started) {
                entered.countDown();
                waitFor(release);
            }
        });
        waitFor(entered);
        assertTrue(handle.cancel());
        release.countDown();
        var result = handle.await();
        assertEquals(RunStatus.CANCELLED, result.status());
        assertEquals(2, events.size());
        checkProgress(handle, result, events);
        model.assertExhausted();
    }

    @Test
    void simultaneousOwnersCanSteerAndCancelOnlyTheirOwnRuns() {
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var model = ScriptedChatModel.builder();
        for (int i = 0; i < 2; i++) {
            model.respond(call -> {
                entered.countDown();
                waitFor(release);
                return ModelResponse.text("initial");
            });
        }
        var provider = model.respond(call -> ModelResponse.text(call.request().messages().getLast().text()))
                .build();
        var spec = agent(provider);
        var runtime = AgentRuntime.builder().build();
        var first = new ArrayList<RunEvent>();
        var second = new ArrayList<RunEvent>();
        var a = runtime.start(spec, request("a").build(), first::add);
        var b = runtime.start(spec, request("b").build(), second::add);
        waitFor(entered);
        assertNotEquals(a.runId(), b.runId());
        assertTrue(a.steer("for-a-only"));
        assertTrue(b.cancel());
        release.countDown();
        var ra = a.await();
        var rb = b.await();
        assertEquals(RunStatus.COMPLETED, ra.status());
        assertEquals("for-a-only", ra.output());
        assertEquals(RunStatus.CANCELLED, rb.status());
        assertEquals(List.of(Message.user("a"), Message.assistant("initial"), Message.user("for-a-only")),
                provider.calls().getLast().request().messages());
        checkProgress(a, ra, first);
        checkProgress(b, rb, second);
        provider.assertExhausted();
    }

    @Test
    void cancellationInTheStepListenerKeepsTheStepButStartsNoFurtherWork() {
        var release = new CountDownLatch(1);
        var model = ScriptedChatModel.builder().respond(call -> {
            waitFor(release);
            return new ModelResponse("available", "", List.of(new ToolCall("1", "hidden", "{}")),
                    StopReason.TOOL_CALLS, Optional.of(new TokenUsage(4, 1)));
        }).build();
        var events = new ArrayList<RunEvent>();
        var handle = AgentRuntime.builder().build().start(agent(model), request("owner").build(), events::add);
        var selfWaitRejected = new AtomicBoolean();
        var cancelAccepted = new AtomicBoolean();
        var terminal = new AtomicReference<RunResult>();
        handle.subscribe(event -> {
            if (event instanceof RunEvent.StepFinished) {
                try {
                    handle.await();
                } catch (IllegalStateException expected) {
                    selfWaitRejected.set(true);
                }
                cancelAccepted.set(handle.cancel());
            }
            if (event instanceof RunEvent.Terminal) {
                terminal.set(handle.await());
            }
        });
        release.countDown();
        var result = handle.await();
        assertTrue(selfWaitRejected.get());
        assertTrue(cancelAccepted.get());
        assertSame(result, terminal.get());
        assertEquals(RunStatus.CANCELLED, result.status());
        assertEquals("available", result.output());
        assertEquals(1, result.steps().size());
        assertEquals(Optional.of(new TokenUsage(4, 1)), result.usage());
        checkProgress(handle, result, events);
        model.assertExhausted();
    }

    @Test
    void cancelFromTextDeliveryStopsTheStreamAndPreservesOnlyTheReceivedPrefix() {
        var allowText = new CountDownLatch(1);
        var reference = new AtomicReference<RunHandle>();
        var model = ScriptedChatModel.builder().reply(ModelResponse.text("ab"), List.of(
                new ModelDelta.Text("a"), new ModelDelta.Text("b"))).build();
        var events = new ArrayList<RunEvent>();
        var text = new StringBuilder();
        var input = request("owner").onText(chunk -> {
            waitFor(allowText);
            text.append(chunk);
            reference.get().cancel();
        }).build();
        var handle = AgentRuntime.builder().build().start(agent(model), input, events::add);
        reference.set(handle);
        allowText.countDown();
        var result = handle.await();
        assertEquals(RunStatus.CANCELLED, result.status());
        assertEquals("a", result.output());
        assertEquals("a", text.toString());
        assertTrue(result.steps().isEmpty());
        checkProgress(handle, result, events);
        model.assertExhausted();
    }

    @Test
    void lateReplayCanOverlapCompletionAndSelfUnsubscribeWithoutHoldingTheProgressLock() throws Exception {
        var entered = new CountDownLatch(1);
        var unblockModel = new CountDownLatch(1);
        var replaying = new CountDownLatch(1);
        var unblockReplay = new CountDownLatch(1);
        var model = ScriptedChatModel.builder().respond(call -> {
            entered.countDown();
            waitFor(unblockModel);
            return ModelResponse.text("complete");
        }).build();
        var events = new ArrayList<RunEvent>();
        var handle = AgentRuntime.builder().build().start(agent(model), request("alice").build(), events::add);
        waitFor(entered);
        var detached = new ArrayList<RunEvent>();
        var registration = new AtomicReference<RunHandle.Subscription>();
        registration.set(handle.subscribe(event -> {
            detached.add(event);
            if (event instanceof RunEvent.StepFinished) {
                registration.get().close();
            }
        }));
        var late = new ArrayList<RunEvent>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var sub = pool.submit(() -> handle.subscribe(event -> {
                late.add(event);
                if (event instanceof RunEvent.Started) {
                    replaying.countDown();
                    waitFor(unblockReplay);
                }
            }));
            waitFor(replaying);
            var waits = new ArrayList<Future<RunResult>>();
            for (int i = 0; i < 4; i++) {
                waits.add(pool.submit(handle::await));
            }
            unblockModel.countDown();
            for (var wait : waits) {
                assertSame(wait.get(3, TimeUnit.SECONDS), handle.await());
            }
            unblockReplay.countDown();
            sub.get(3, TimeUnit.SECONDS).close();
        } finally {
            unblockModel.countDown();
            unblockReplay.countDown();
        }
        assertEquals(events, late);
        assertEquals(events.subList(0, events.size() - 1), detached);
        assertEquals(RunStatus.COMPLETED, handle.status());
        checkProgress(handle, handle.await(), events);
    }

    @Test
    void acceptedSteeringAndCancellationCannotLoseARaceWithAReturningAnswer() {
        var runtime = AgentRuntime.builder().build();
        for (int i = 0; i < 80; i++) {
            var arrived = new CountDownLatch(1);
            var go = new CountDownLatch(1);
            var model = ScriptedChatModel.builder().respond(call -> {
                arrived.countDown();
                waitFor(go);
                return ModelResponse.text("initial");
            }).reply(ModelResponse.text("revised")).build();
            var events = new ArrayList<RunEvent>();
            var handle = runtime.start(agent(model), request("alice").build(), events::add);
            waitFor(arrived);
            go.countDown();
            if (i % 2 == 0) {
                var accepted = handle.cancel();
                assertEquals(accepted ? RunStatus.CANCELLED : RunStatus.COMPLETED, handle.await().status());
                assertEquals(1, model.callCount());
            } else {
                var accepted = handle.steer("update");
                assertEquals(accepted ? "revised" : "initial", handle.await().output());
                assertEquals(accepted ? 2 : 1, model.callCount());
            }
            checkProgress(handle, handle.await(), events);
        }
    }

    @Test
    void neitherAnUncooperativeModelNorAnUnexpectedWorkerExitCanStrandWaiters() throws Exception {
        for (boolean crash : List.of(false, true)) {
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var model = new ChatModel() {
                public ModelConfig config() {
                    return new ModelConfig("fixture", ModelCapabilities.unknown());
                }

                public ModelResponse generate(ModelRequest q) {
                    entered.countDown();
                    waitFor(release);
                    if (crash) {
                        throw new AssertionError("sensitive worker error");
                    }
                    return ModelResponse.text("completed despite cancellation");
                }

                public ModelResponse stream(ModelRequest q, Consumer<ModelDelta> output) {
                    throw new AssertionError("Unexpected stream");
                }
            };
            var events = new ArrayList<RunEvent>();
            var handle = AgentRuntime.builder().build().start(agent(model), request("a").build(), events::add);
            waitFor(entered);
            if (!crash) {
                assertTrue(handle.cancel());
            }
            release.countDown();
            var waiting = new FutureTask<>(handle::await);
            Thread.startVirtualThread(waiting);
            var result = waiting.get(4, TimeUnit.SECONDS);
            assertEquals(crash ? RunStatus.FAILED : RunStatus.CANCELLED, result.status());
            assertEquals(crash ? Optional.of(RunFailure.WORKER_ERROR) : Optional.empty(), result.failure());
            assertFalse(result.toString().contains("sensitive"));
            assertFalse(events.toString().contains("sensitive"));
            checkProgress(handle, result, events);
        }
    }

    @Test
    void externalCancellationBeatsAnAdapterErrorWhileUnwinding() {
        var signal = new AtomicBoolean();
        var model = ScriptedChatModel.builder().respond(call -> {
            signal.set(true);
            throw new IllegalStateException("transport terminated");
        }).build();
        var events = new ArrayList<RunEvent>();
        var reported = new AtomicBoolean();
        var runtime = AgentRuntime.builder().diagnostics((id, error) -> reported.set(true)).build();
        var handle = runtime.start(agent(model), request("owner").cancellation(signal::get).build(), events::add);
        var result = handle.await();
        assertEquals(RunStatus.CANCELLED, result.status());
        assertFalse(reported.get());
        assertTrue(result.steps().isEmpty());
        checkProgress(handle, result, events);
        model.assertExhausted();
    }

    @Test
    void cancellationAcceptedWhileReadingAnExternalTokenIsImmediatelyVisible() throws Exception {
        var control = new RunControl();
        var handle = new RunHandle(control);
        var checking = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var token = control.combine(() -> {
            checking.countDown();
            waitFor(release);
            return false;
        });
        var read = new FutureTask<>(token::isCancelled);
        Thread.startVirtualThread(read);
        waitFor(checking);
        assertTrue(handle.cancel());
        release.countDown();
        assertTrue(read.get(3, TimeUnit.SECONDS));
    }

    @Test
    void brokenCancellationSignalsStillReachATerminalResult() {
        var model = ScriptedChatModel.of();
        var events = new ArrayList<RunEvent>();
        var input = request("alice").cancellation(() -> {
            throw new IllegalStateException("private cancellation source");
        }).build();
        var handle = AgentRuntime.builder().build().start(agent(model), input, events::add);
        var result = handle.await();
        assertEquals(RunStatus.FAILED, result.status());
        assertFalse(result.toString().contains("private"));
        checkProgress(handle, result, events);
        model.assertExhausted();
    }

    @Test
    void assertionFailureInAnEarlierTerminalCallbackCannotHideCompletionFromOtherListeners() {
        var model = ScriptedChatModel.of(ModelResponse.text("answer"));
        var input = request("owner").onEvent(event -> {
            if (event instanceof RunEvent.Terminal) {
                throw new AssertionError("terminal subscriber");
            }
        }).build();
        var healthy = new ArrayList<RunEvent>();
        var handle = AgentRuntime.builder().build().start(agent(model), input, healthy::add);
        var result = handle.await();
        var replay = new ArrayList<RunEvent>();
        handle.subscribe(replay::add);
        assertEquals(replay, healthy);
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals("answer", result.output());
        checkProgress(handle, result, healthy);
        model.assertExhausted();
    }

    @Test
    void nonfatalObserverErrorsCannotChangeTextOrFailuresInEitherEntryPoint() {
        var runtime = AgentRuntime.builder().diagnostics((id, problem) -> {
            throw new AssertionError("diagnostic subscriber");
        }).build();
        for (boolean async : List.of(false, true)) {
            var model = ScriptedChatModel.builder().reply(ModelResponse.text("answer"))
                    .fail(() -> new IllegalStateException("model problem")).build();
            var input = request("owner").onEvent(event -> {
                throw new LinkageError("broken extension");
            }).onText(text -> {
                throw new AssertionError("text subscriber");
            }).build();
            var spec = agent(model);
            var answer = async ? runtime.start(spec, input, ignored -> {}).await() : runtime.run(spec, input);
            assertEquals("answer", answer.output());
            assertEquals(RunStatus.COMPLETED, answer.status());
            var failed = async ? runtime.start(spec, input, ignored -> {}).await() : runtime.run(spec, input);
            assertEquals(Optional.of(RunFailure.MODEL_ERROR), failed.failure());
            model.assertExhausted();
        }
    }

    @Test
    void externalCancellationClosesControlsBeforeDeliveringACompletedStep() {
        for (var reply : List.of(ModelResponse.text("late"),
                ModelResponse.tools(List.of(new ToolCall("id", "absent", "{}"))))) {
            var signal = new AtomicBoolean();
            var release = new CountDownLatch(1);
            var model = new ChatModel() {
                public ModelConfig config() {
                    return new ModelConfig("fixture", ModelCapabilities.unknown(ModelCapabilities.Feature.TOOLS));
                }

                public ModelResponse generate(ModelRequest q) {
                    waitFor(release);
                    signal.set(true);
                    return reply;
                }

                public ModelResponse stream(ModelRequest q, Consumer<ModelDelta> output) {
                    throw new AssertionError("Unexpected stream");
                }
            };
            var attempts = new ArrayList<Boolean>();
            var input = request("owner").cancellation(signal::get).build();
            var handle = AgentRuntime.builder().build().start(agent(model), input, ignored -> {});
            handle.subscribe(event -> {
                if (event instanceof RunEvent.StepFinished) {
                    attempts.add(handle.steer("late"));
                    attempts.add(handle.cancel());
                }
            });
            release.countDown();
            var result = handle.await();
            assertEquals(RunStatus.CANCELLED, result.status());
            assertEquals(1, result.steps().size());
            if (!reply.toolCalls().isEmpty()) {
                assertInstanceOf(ToolResult.Cancelled.class, result.steps().getFirst().toolResults().getFirst().result());
            }
            assertEquals(List.of(false, false), attempts);
        }
    }
}
