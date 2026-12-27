package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.locks.LockSupport;

import static io.github.nondirectional.nonchain.agent.ToolEffect.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class SideEffectRecoveryTest {
    private record Empty() {}

    private static final RunIdentity ALICE = new RunIdentity("tenant", "alice");
    private static final SessionKey HOME = new SessionKey(ALICE, "bot", "same");
    private static final ModelResponse CALLS = ModelResponse.tools(List.of(new ToolCall("a", "first", "{}"),
            new ToolCall("b", "second", "{}")));

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(ALICE).sessionId("same").input("input");
    }

    private static Tool<Empty, String> change(String name, Tool.Handler<Empty, String> handler) {
        return Tool.define(name, name, Empty.class, String.class, handler).withSideEffects();
    }

    private enum Boundary { CALL_QUOTA, TOKEN_LIMIT, COMMIT_CONFLICT }

    @Test
    void parallelHandlersRunOnceWhenTheNextStepExceedsQuotaOrCommitConflicts() {
        for (var boundary : List.of(Boundary.CALL_QUOTA, Boundary.COMMIT_CONFLICT)) {
            for (boolean streaming : List.of(true, false)) {
                verifyRecovery(boundary, streaming);
            }
        }
    }

    @Test
    void growthFromParallelResultsStopsTheNextRequestWithoutReplayingEitherEffect() {
        for (boolean streaming : List.of(true, false)) {
            verifyRecovery(Boundary.TOKEN_LIMIT, streaming);
        }
    }

    private static void verifyRecovery(Boundary boundary, boolean streaming) {
        boolean budget = boundary != Boundary.COMMIT_CONFLICT;
        var memory = new InMemorySessionStore();
        var writes = new AtomicInteger();
        var store = new SessionStore() {
            @Override
            public Session load(SessionKey key) {
                return memory.load(key);
            }

            @Override
            public long append(SessionKey key, long version, List<Message> entries) {
                writes.incrementAndGet();
                memory.append(key, version, List.of(Message.user("other run")));
                return memory.append(key, version, entries);
            }
        };
        var firstCount = new AtomicInteger();
        var secondCount = new AtomicInteger();
        var keys = new ConcurrentHashMap<String, String>();
        var secondReturned = new CountDownLatch(1);
        var records = new ConcurrentLinkedQueue<ToolEffect>();
        var first = change("first", (host, ignored) -> {
            firstCount.incrementAndGet();
            keys.put("first", host.idempotencyKey().orElseThrow());
            await(secondReturned);
            return "result one";
        });
        var second = change("second", (host, ignored) -> {
            secondCount.incrementAndGet();
            keys.put("second", host.idempotencyKey().orElseThrow());
            return "result two";
        });
        var script = ScriptedChatModel.builder().reply(CALLS);
        if (!budget) {
            script.reply(ModelResponse.text("done"));
        }
        if (boundary == Boundary.TOKEN_LIMIT) {
            script.config(new ModelConfig("small", ModelCapabilities.of(100, 25, ModelCapabilities.Feature.values())));
        }
        var model = script.build();
        var spec = AgentSpec.builder().name("bot").model(model).tools(first, second).build();
        var traces = new InMemoryTraceStore(1);
        var events = new ArrayList<RunEvent>();
        var input = request().modelCallBudget(boundary == Boundary.CALL_QUOTA ? 1 : 2).onEvent(events::add);
        if (streaming) {
            input.onText(ignored -> {});
        }
        var estimates = new ArrayList<ModelRequest>();
        var builder = AgentRuntime.builder().maxParallelTools(2).authorization(access -> true);
        if (boundary == Boundary.TOKEN_LIMIT) {
            builder.tokenBudget(TokenBudget.reserveOutput(10, (active, settings, message, stream) -> {
                estimates.add(message);
                return message.messages().stream().anyMatch(m -> m.role() == Message.Role.TOOL) ? 91 : 1;
            }));
        }
        try (var runtime = builder.sessionStore(store).telemetry(Telemetry.metadata(traces))
                .toolEffectRecorder((owner, effect) -> {
                    assertEquals(HOME, owner);
                    records.add(effect);
                    if (effect.status() == RETURNED && effect.position() == 2) {
                        secondReturned.countDown();
                    }
                }).build()) {
            var result = runtime.run(spec, input.build());
            assertEquals(budget ? RunStatus.BUDGET_EXCEEDED : RunStatus.FAILED, result.status());
            assertEquals(budget ? Optional.empty() : Optional.of(RunFailure.SESSION_CONFLICT), result.failure());
            assertEquals(budget ? 0 : 1, writes.get());
            assertEquals(budget ? List.of() : List.of(Message.user("other run")), memory.load(HOME).transcript().entries());
            assertEquals(1, firstCount.get());
            assertEquals(1, secondCount.get());
            assertEquals(budget ? 1 : 2, model.callCount());
            assertEquals(model.callCount(), result.steps().size());
            var expected = List.of(new ToolEffect(result.runId(), 1, 1, "first", RETURNED, keys.get("first")),
                    new ToolEffect(result.runId(), 1, 2, "second", RETURNED, keys.get("second")));
            assertEquals(expected, result.effects());
            assertEquals(4, records.size());
            assertEquals(expected.reversed(), records.stream().filter(e -> e.status() == RETURNED).toList());
            assertNotEquals(keys.get("first"), keys.get("second"));
            for (var effect : expected) {
                assertEquals(effect.idempotencyKey(), keys.get(effect.toolName()));
                assertEquals(List.of(PENDING, RETURNED), records.stream()
                        .filter(r -> r.idempotencyKey().equals(effect.idempotencyKey())).map(ToolEffect::status).toList());
            }
            assertEquals(List.of(new ToolAction("a", new ToolResult.Success("result one")),
                    new ToolAction("b", new ToolResult.Success("result two"))), result.steps().getFirst().toolResults());
            var nextInput = List.of(Message.user("input"), CALLS.asMessage(), Message.toolResult("a", "result one"),
                    Message.toolResult("b", "result two"));
            if (boundary == Boundary.TOKEN_LIMIT) {
                assertEquals(2, estimates.size());
                assertEquals(nextInput, estimates.getLast().messages());
                assertEquals(List.of(new TokenEstimate(1, 1, 90, 10, 10),
                        new TokenEstimate(2, 91, 90, 10, 10)), result.estimates());
                assertEquals(1, events.stream().filter(RunEvent.ModelStarted.class::isInstance).count());
            } else {
                assertTrue(result.estimates().isEmpty());
            }
            if (!budget) {
                assertEquals(nextInput, model.calls().getLast().request().messages());
            }
            assertEquals(List.of(new RunEvent.Terminal(result.runId(), result.status(), result.steps().size())),
                    events.stream().filter(RunEvent.Terminal.class::isInstance).toList());
            var trace = traces.find(HOME, result.runId()).orElseThrow();
            assertEquals(result.status(), trace.status());
            for (String key : keys.values()) {
                assertFalse((events.toString() + result + TraceCodec.encode(trace)).contains(key));
            }
            model.assertExhausted();
        }
    }

    private static void await(CountDownLatch latch) throws InterruptedException {
        assertTrue(latch.await(5, TimeUnit.SECONDS));
    }

    @Test
    void repeatedModelCallIdsHaveDistinctHostKeysAcrossStepsAndRunsWithoutExternalRecording() {
        var keys = new ArrayList<String>();
        var tool = change("first", (host, input) -> {
            keys.add(host.idempotencyKey().orElseThrow());
            return "ok";
        });
        var request = ModelResponse.tools(List.of(new ToolCall("reused", "first", "{}")));
        var model = ScriptedChatModel.of(request, request, ModelResponse.text("done"), request, ModelResponse.text("done"));
        var spec = AgentSpec.builder().name("bot").model(model).tools(tool).build();
        try (var runtime = AgentRuntime.builder().authorization(access -> true).build()) {
            var alice = runtime.run(spec, request().build());
            var bob = runtime.run(spec, request().identity(new RunIdentity("tenant", "bob")).build());
            assertEquals(List.of(new ToolEffect(alice.runId(), 1, 1, "first", RETURNED, keys.get(0)),
                    new ToolEffect(alice.runId(), 2, 1, "first", RETURNED, keys.get(1))), alice.effects());
            assertEquals(List.of(new ToolEffect(bob.runId(), 1, 1, "first", RETURNED, keys.get(2))), bob.effects());
            assertEquals(3, keys.stream().distinct().count());
            assertEquals(List.of(alice.effects().getFirst().idempotencyKey(), alice.effects().getLast().idempotencyKey(),
                    bob.effects().getFirst().idempotencyKey()), keys);
            assertTrue(keys.stream().noneMatch(key -> key.contains("reused")));
            model.assertExhausted();
        }
    }

    @Test
    void uncertainOperationStopsPeersBeforeHostRecordingAndLeavesQueuedWorkUnstarted() {
        var bothEntered = new CountDownLatch(2);
        var peerExited = new CountDownLatch(1);
        var peerStopped = new AtomicBoolean();
        var thirdCount = new AtomicInteger();
        var first = change("first", (host, input) -> {
            bothEntered.countDown();
            await(bothEntered);
            throw new IllegalStateException("private-unknown");
        });
        var second = change("second", (host, input) -> {
            bothEntered.countDown();
            await(bothEntered);
            long until = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!host.cancellation().isCancelled() && System.nanoTime() - until < 0) {
                LockSupport.parkNanos(100_000);
            }
            peerStopped.set(host.cancellation().isCancelled());
            peerExited.countDown();
            return "stopped";
        });
        var third = change("third", (host, input) -> {
            thirdCount.incrementAndGet();
            return "unexpected";
        });
        var calls = new ArrayList<>(CALLS.toolCalls());
        calls.add(new ToolCall("c", "third", "{}"));
        var model = ScriptedChatModel.of(ModelResponse.tools(calls));
        var spec = AgentSpec.builder().name("bot").model(model).tools(first, second, third).build();
        try (var runtime = AgentRuntime.builder().authorization(access -> true).maxParallelTools(2)
                .toolEffectRecorder((owner, effect) -> {
                    if (effect.status() == UNKNOWN) {
                        await(peerExited);
                    }
                }).build()) {
            var result = runtime.start(spec, request().build(), ignored -> {}).await();
            assertTrue(peerStopped.get());
            assertEquals(0, thirdCount.get());
            assertEquals(Optional.of(RunFailure.TOOL_OUTCOME_UNKNOWN), result.failure());
            assertEquals(List.of(UNKNOWN, RETURNED), result.effects().stream().map(ToolEffect::status).toList());
            assertEquals(List.of("first", "second"), result.effects().stream().map(ToolEffect::toolName).toList());
            assertEquals(List.of(1, 2), result.effects().stream().map(ToolEffect::position).toList());
            assertEquals(3, result.steps().getFirst().toolResults().size());
            assertEquals(List.of("a", "b", "c"),
                    result.steps().getFirst().toolResults().stream().map(ToolAction::callId).toList());
            model.assertExhausted();
        }
    }

    @Test
    void cancellationDuringTheHandlerLeavesTheReturnedFactButNoPartialHistory() {
        var stopped = new AtomicBoolean();
        var memory = new InMemorySessionStore();
        var updates = new ArrayList<ToolEffect>();
        var tool = change("first", (host, input) -> {
            stopped.set(true);
            return "acknowledged";
        });
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("a", "first", "{}"))));
        var spec = AgentSpec.builder().name("bot").model(model).tools(tool).build();
        try (var runtime = AgentRuntime.builder().authorization(access -> true).sessionStore(memory)
                .toolEffectRecorder((owner, effect) -> {
                    updates.add(effect);
                    if (effect.status() == RETURNED) {
                        stopped.set(false);
                    }
                }).build()) {
            var result = runtime.run(spec, request().cancellation(stopped::get).build());
            assertEquals(RunStatus.CANCELLED, result.status());
            assertEquals(List.of(new ToolEffect(result.runId(), 1, 1, "first", RETURNED,
                    updates.getFirst().idempotencyKey())), result.effects());
            assertEquals(List.of(PENDING, RETURNED), updates.stream().map(ToolEffect::status).toList());
            assertEquals(Session.empty(HOME), memory.load(HOME));
            model.assertExhausted();
        }
    }

    @Test
    void uncertainOperationStopsPeersBeforeReadingABlockingHostSignal() {
        var bothEntered = new CountDownLatch(2);
        var readingSignal = new CountDownLatch(1);
        var releaseSignal = new CountDownLatch(1);
        var signalRead = new AtomicBoolean();
        var failedThread = new AtomicReference<Thread>();
        var peerStopped = new AtomicBoolean();
        var thirdCount = new AtomicInteger();
        var first = change("first", (host, input) -> {
            bothEntered.countDown();
            await(bothEntered);
            failedThread.set(Thread.currentThread());
            throw new IllegalStateException("outcome uncertain");
        });
        var second = change("second", (host, input) -> {
            bothEntered.countDown();
            await(bothEntered);
            await(readingSignal);
            if (host.cancellation().isCancelled()) {
                peerStopped.set(true);
                releaseSignal.countDown();
            }
            return "stopped";
        });
        var third = change("third", (host, input) -> {
            thirdCount.incrementAndGet();
            releaseSignal.countDown();
            return "unexpected";
        });
        var calls = new ArrayList<>(CALLS.toolCalls());
        calls.add(new ToolCall("c", "third", "{}"));
        var model = ScriptedChatModel.of(ModelResponse.tools(calls));
        var spec = AgentSpec.builder().name("bot").model(model).tools(first, second, third).build();
        try (var runtime = AgentRuntime.builder().authorization(access -> true).maxParallelTools(2).build()) {
            var result = runtime.run(spec, request().cancellation(() -> {
                if (failedThread.compareAndSet(Thread.currentThread(), null)) {
                    readingSignal.countDown();
                    try {
                        await(releaseSignal);
                        signalRead.set(true);
                    } catch (InterruptedException stop) {
                        Thread.currentThread().interrupt();
                    }
                }
                return false;
            }).build());
            assertTrue(signalRead.get());
            assertEquals(0, thirdCount.get());
            assertTrue(peerStopped.get());
            assertEquals(Optional.of(RunFailure.TOOL_OUTCOME_UNKNOWN), result.failure());
            assertEquals(List.of(UNKNOWN, RETURNED), result.effects().stream().map(ToolEffect::status).toList());
            assertEquals(List.of("a", "b", "c"),
                    result.steps().getFirst().toolResults().stream().map(ToolAction::callId).toList());
            model.assertExhausted();
        }
    }

    @Test
    void hostCancellationDuringAnUncertainOperationIsObservedBeforeTheRecorderResetsIt() {
        var stopped = new AtomicBoolean();
        var first = change("first", (host, input) -> {
            stopped.set(true);
            throw new IllegalStateException("lost acknowledgment");
        });
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("a", "first", "{}"))));
        var spec = AgentSpec.builder().name("bot").model(model).tools(first).build();
        try (var runtime = AgentRuntime.builder().authorization(access -> true)
                .toolEffectRecorder((owner, effect) -> stopped.set(false)).build()) {
            var result = runtime.run(spec, request().cancellation(stopped::get).build());
            assertEquals(RunStatus.CANCELLED, result.status());
            assertFalse(stopped.get());
            assertEquals(List.of(UNKNOWN), result.effects().stream().map(ToolEffect::status).toList());
            model.assertExhausted();
        }
    }

    private enum CancelAt {
        PENDING, NOT_STARTED, HANDLER, RETURNED, ORDINARY, ORDINARY_THROW, COOPERATIVE_STOP, NEVER
    }

    @Test
    void siblingFailureDoesNotMaskTheHostsCancellationFromAStillRunningPeer() {
        for (var point : CancelAt.values()) {
            verifyPeerCancellation(point);
        }
    }

    private static void verifyPeerCancellation(CancelAt point) {
        var stopped = new AtomicBoolean();
        var ready = new CountDownLatch(1);
        var firstFinished = new CountDownLatch(1);
        var secondCalls = new AtomicInteger();
        var thirdCalls = new AtomicInteger();
        var memory = new InMemorySessionStore();
        boolean before = point == CancelAt.PENDING || point == CancelAt.NOT_STARTED;
        boolean ordinary = point == CancelAt.ORDINARY || point == CancelAt.ORDINARY_THROW
                || point == CancelAt.COOPERATIVE_STOP;
        boolean cancelled = point != CancelAt.NEVER && point != CancelAt.COOPERATIVE_STOP;
        var first = change("first", (host, ignored) -> {
            await(ready);
            throw new java.io.IOException("uncertain");
        });
        var second = Tool.define("second", "second", Empty.class, String.class, (host, ignored) -> {
            secondCalls.incrementAndGet();
            ready.countDown();
            await(firstFinished);
            if (point == CancelAt.HANDLER || point == CancelAt.ORDINARY || point == CancelAt.ORDINARY_THROW) {
                stopped.set(true);
            }
            if (point == CancelAt.ORDINARY_THROW || point == CancelAt.COOPERATIVE_STOP) {
                host.cancellation().throwIfCancelled();
            }
            return "returned";
        });
        var third = change("third", (host, input) -> {
            thirdCalls.incrementAndGet();
            return "unexpected";
        });
        var calls = new ArrayList<>(CALLS.toolCalls());
        calls.add(new ToolCall("c", "third", "{}"));
        var model = ScriptedChatModel.of(ModelResponse.tools(calls));
        var spec = AgentSpec.builder().name("bot").model(model)
                .tools(first, ordinary ? second : second.withSideEffects(), third).build();
        var input = request().cancellation(stopped::get).onEvent(event -> {
            if (event instanceof RunEvent.ToolFinished finish) {
                if (finish.position() == 1) {
                    firstFinished.countDown();
                } else {
                    // A terminal listener resetting the token must not erase an earlier decision.
                    stopped.set(false);
                }
            }
        }).build();
        try (var runtime = AgentRuntime.builder().authorization(access -> true).maxParallelTools(2)
                .sessionStore(memory).toolEffectRecorder((owner, effect) -> {
                    if (effect.position() != 2) {
                        return;
                    }
                    if (before && effect.status() == PENDING) {
                        ready.countDown();
                        await(firstFinished);
                    }
                    if (point.name().equals(effect.status().name())) {
                        stopped.set(true);
                    } else if (effect.status() == RETURNED || effect.status() == NOT_STARTED) {
                        stopped.set(false);
                    }
                }).build()) {
            var result = runtime.run(spec, input);
            assertEquals(cancelled ? RunStatus.CANCELLED : RunStatus.FAILED, result.status(), point.name());
            assertEquals(cancelled ? Optional.empty() : Optional.of(RunFailure.TOOL_OUTCOME_UNKNOWN), result.failure());
            assertEquals(ordinary ? List.of(UNKNOWN)
                            : List.of(UNKNOWN, before ? NOT_STARTED : RETURNED),
                    result.effects().stream().map(ToolEffect::status).toList());
            assertEquals(before ? 0 : 1, secondCalls.get());
            assertEquals(0, thirdCalls.get());
            assertEquals(List.of("a", "b", "c"),
                    result.steps().getFirst().toolResults().stream().map(ToolAction::callId).toList());
            assertEquals(Session.empty(HOME), memory.load(HOME));
            model.assertExhausted();
        }
    }

    @Test
    void aTransientHostStopReadByAnExternalHandlerIsNotAnIndependentDependencyFailure() {
        for (boolean hostStop : List.of(true, false)) {
            for (boolean poll : List.of(false, true)) {
                var stopped = new AtomicBoolean();
                var handlers = new AtomicInteger();
                var observed = new AtomicBoolean();
                var first = change("first", (host, ignored) -> {
                    handlers.incrementAndGet();
                    stopped.set(hostStop);
                    if (poll) {
                        observed.set(host.cancellation().isCancelled());
                    } else {
                        try {
                            host.cancellation().throwIfCancelled();
                        } catch (java.util.concurrent.CancellationException stop) {
                            observed.set(true);
                            throw stop;
                        }
                    }
                    throw new java.util.concurrent.CancellationException("dependency");
                });
                var second = change("second", (host, ignored) -> {
                    handlers.incrementAndGet();
                    return "unexpected";
                });
                var model = ScriptedChatModel.of(CALLS);
                var spec = AgentSpec.builder().name("bot").model(model).tools(first, second).build();
                try (var runtime = AgentRuntime.builder().authorization(access -> true).build()) {
                    var result = runtime.run(spec, request().cancellation(() -> stopped.getAndSet(false)).build());
                    assertEquals(hostStop, observed.get());
                    assertEquals(hostStop ? RunStatus.CANCELLED : RunStatus.FAILED, result.status());
                    assertEquals(hostStop ? Optional.empty() : Optional.of(RunFailure.TOOL_OUTCOME_UNKNOWN),
                            result.failure());
                    assertEquals(List.of(UNKNOWN), result.effects().stream().map(ToolEffect::status).toList());
                    assertEquals(1, handlers.get());
                    assertEquals(2, result.steps().getFirst().toolResults().size());
                    model.assertExhausted();
                }
            }
        }
    }
}
