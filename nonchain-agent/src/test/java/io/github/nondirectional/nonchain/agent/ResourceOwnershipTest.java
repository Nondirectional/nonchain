package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.TraceFixture.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(10)
class ResourceOwnershipTest {
    private static final class HostModel extends AbstractChatModel implements AutoCloseable {
        private final AtomicInteger closes = new AtomicInteger();
        private final AtomicInteger calls = new AtomicInteger();
        private final AtomicReference<Thread> thread = new AtomicReference<>();

        HostModel() {
            super(new ModelConfig("host", ModelCapabilities.unknown()));
        }

        @Override
        protected ModelResponse doGenerate(ModelRequest request) {
            if (closes.get() != 0) {
                throw new IllegalStateException("Shared model was closed");
            }
            thread.set(Thread.currentThread());
            calls.incrementAndGet();
            return DONE;
        }

        @Override
        public void close() {
            closes.incrementAndGet();
        }
    }

    @Test
    void hostOwnsThePoolModelAndTraceStoreAcrossRunsAndRuntimeShutdown() throws Exception {
        var model = new HostModel();
        var pool = Executors.newSingleThreadExecutor();
        var store = new InMemoryTraceStore(4);
        var spec = spec(model);
        var request = input().build();
        var builder = AgentRuntime.builder().executor(pool).telemetry(Telemetry.metadata(store));
        try (pool; model) {
            var caller = Thread.currentThread();
            var worker = pool.submit(Thread::currentThread).get(3, TimeUnit.SECONDS);
            for (int i = 1; i <= 2; i++) {
                var runtime = builder.build();
                var sync = runtime.run(spec, request);
                assertEquals(RunStatus.COMPLETED, sync.status());
                assertSame(caller, model.thread.get());
                var async = runtime.start(spec, request, ignored -> {}).await();
                assertEquals(RunStatus.COMPLETED, async.status());
                assertSame(worker, model.thread.get());
                runtime.close();
                runtime.close();
                assertThrows(IllegalStateException.class, () -> runtime.run(spec, request));
                assertThrows(IllegalStateException.class, () -> runtime.start(spec, request, ignored -> {}));
                assertEquals(0, model.closes.get());
                assertFalse(pool.isShutdown());
                assertEquals(i * 2, store.size());
                var key = SessionKey.of(spec, request);
                assertTrue(store.find(key, sync.runId()).isPresent());
                assertTrue(store.find(key, async.runId()).isPresent());
                assertTrue(pool.submit(() -> TraceContext.current().isEmpty()).get(3, TimeUnit.SECONDS));
            }
            assertEquals(DONE, model.generate(ModelRequest.user("outside")));
            assertEquals(5, model.calls.get());
        }
        assertEquals(1, model.closes.get());
        assertTrue(pool.isTerminated());
    }

    @Test
    void defaultThreadsAreVirtualAndInheritNoCallerData() {
        var owners = new ArrayList<Thread>();
        var inherited = new InheritableThreadLocal<String>();
        var seen = new ArrayList<String>();
        var model = new AbstractChatModel(new ModelConfig("test", ModelCapabilities.unknown())) {
            @Override
            protected ModelResponse doGenerate(ModelRequest request) {
                owners.add(Thread.currentThread());
                seen.add(inherited.get());
                return DONE;
            }
        };
        inherited.set("sensitive-user");
        try (var runtime = AgentRuntime.builder().maxConcurrentAsyncRuns(1).build()) {
            for (int i = 0; i < 2; i++) {
                var result = runtime.start(spec(model), input().build(), ignored -> {}).await();
                assertEquals(RunStatus.COMPLETED, result.status());
            }
            assertEquals("sensitive-user", inherited.get());
            assertEquals(2, owners.size());
            assertNotSame(owners.getFirst(), owners.getLast());
            assertTrue(owners.stream().allMatch(Thread::isVirtual));
            assertNull(seen.getFirst());
            assertNull(seen.getLast());
        } finally {
            inherited.remove();
        }
    }

    @Test
    void aRejectedSubmissionReleasesItsSlotWithoutPublishingProgress() {
        var reject = new AtomicBoolean(true);
        Executor executor = task -> {
            if (reject.getAndSet(false)) {
                throw new RejectedExecutionException("Full");
            }
            task.run();
        };
        var store = new InMemoryTraceStore(1);
        var events = new ArrayList<RunEvent>();
        var model = ScriptedChatModel.of(DONE);
        var runtime = AgentRuntime.builder().executor(executor).maxConcurrentAsyncRuns(1)
                .telemetry(Telemetry.metadata(store)).build();
        var spec = spec(model);
        var request = input().build();
        assertThrows(RejectedExecutionException.class, () -> runtime.start(spec, request, events::add));
        assertTrue(events.isEmpty());
        assertEquals(0, model.callCount());
        assertEquals(0, store.size());
        var handle = runtime.start(spec, request, events::add);
        assertEquals(RunStatus.COMPLETED, handle.await().status());
        assertEquals(1, events.stream().filter(RunEvent.Started.class::isInstance).count());
        assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
        assertEquals(1, store.size());
        model.assertExhausted();
        assertThrows(IllegalArgumentException.class, () -> AgentRuntime.builder().maxConcurrentAsyncRuns(0));
        assertThrows(IllegalArgumentException.class, () -> AgentRuntime.builder().maxConcurrentAsyncRuns(-1));
        assertThrows(NullPointerException.class, () -> AgentRuntime.builder().executor(null));
    }

    @Test
    void aQueuedCancellationTakesItsSlotUntilDrainedAndNeverCallsTheModel() {
        var queue = new ArrayDeque<Runnable>();
        var model = ScriptedChatModel.of(DONE, DONE);
        var runtime = AgentRuntime.builder().executor(queue::add).maxConcurrentAsyncRuns(1).build();
        var spec = spec(model);
        var request = input().build();
        var events = new ArrayList<RunEvent>();
        var queued = runtime.start(spec, request, events::add);
        assertEquals(RunStatus.PENDING, queued.status());
        assertTrue(queued.cancel());
        assertThrows(RejectedExecutionException.class, () -> runtime.start(spec, request, events::add));
        assertEquals(1, queue.size());
        assertTrue(events.isEmpty());
        assertEquals(RunStatus.COMPLETED, runtime.run(spec, request).status());
        queue.remove().run();
        assertEquals(RunStatus.CANCELLED, queued.await().status());
        assertEquals(1, model.callCount());
        assertEquals(List.of(new RunEvent.Started(queued.runId()),
                new RunEvent.Terminal(queued.runId(), RunStatus.CANCELLED, 0)), events);
        var last = runtime.start(spec, request, ignored -> {});
        runtime.close();
        assertThrows(IllegalStateException.class, () -> runtime.start(spec, request, ignored -> {}));
        queue.remove().run();
        assertEquals(RunStatus.COMPLETED, last.await().status());
        assertTrue(queue.isEmpty());
        model.assertExhausted();
    }

    @Test
    void borrowedWorkerRestoresTheHostScopeAfterSuccessCancellationAndBothFailurePaths() throws Exception {
        var outer = new TraceContext(RunId.create(), 42);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var owner = pool.submit(() -> new TraceScope(outer)).get(3, TimeUnit.SECONDS);
            var worker = pool.submit(Thread::currentThread).get(3, TimeUnit.SECONDS);
            try {
                for (boolean tracing : List.of(true, false)) {
                    var store = new InMemoryTraceStore(4);
                    var runtime = AgentRuntime.builder().executor(pool).maxConcurrentAsyncRuns(1)
                            .telemetry(tracing ? Telemetry.metadata(store) : Telemetry.off()).build();
                    var model = ScriptedChatModel.builder().reply(DONE)
                            .fail(() -> new IllegalStateException("sensitive-model"))
                            .respond(call -> { throw new AssertionError("sensitive-worker"); }).build();
                    var spec = spec(model);
                    for (var mode : List.of("ok", "cancel", "model", "worker")) {
                        var seen = new ArrayList<Optional<TraceContext>>();
                        var events = new ArrayList<RunEvent>();
                        var request = input().cancellation(() -> mode.equals("cancel")).build();
                        var result = runtime.start(spec, request, event -> {
                            events.add(event);
                            seen.add(TraceContext.current());
                        }).await();
                        var expected = switch (mode) {
                            case "ok" -> RunStatus.COMPLETED;
                            case "cancel" -> RunStatus.CANCELLED;
                            default -> RunStatus.FAILED;
                        };
                        assertEquals(expected, result.status());
                        if (expected == RunStatus.FAILED) {
                            assertEquals(mode.equals("model") ? RunFailure.MODEL_ERROR : RunFailure.WORKER_ERROR,
                                    result.failure().orElseThrow());
                        }
                        assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
                        assertFalse(events.toString().contains("sensitive-"));
                        assertEquals(tracing, store.find(SessionKey.of(spec, request), result.runId()).isPresent());
                        assertTrue(seen.stream().allMatch(context -> tracing
                                ? context.orElseThrow().runId().equals(result.runId()) : context.isEmpty()));
                        assertSame(worker, pool.submit(Thread::currentThread).get(3, TimeUnit.SECONDS));
                        assertEquals(Optional.of(outer), pool.submit(TraceContext::current).get(3, TimeUnit.SECONDS));
                    }
                    model.assertExhausted();
                    runtime.close();
                }
            } finally {
                pool.submit(owner::close).get(3, TimeUnit.SECONDS);
            }
            assertTrue(pool.submit(() -> TraceContext.current().isEmpty()).get(3, TimeUnit.SECONDS));
        }
    }

    @Test
    void closingWhileThePoolIsBusyDoesNotInterruptRunningOrQueuedRequests() throws Exception {
        var entered = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var model = ScriptedChatModel.builder().respond(call -> {
            entered.complete(null);
            release.orTimeout(4, TimeUnit.SECONDS).join();
            return DONE;
        }).reply(DONE).build();
        var spec = spec(model);
        try (var pool = Executors.newSingleThreadExecutor()) {
            var runtime = AgentRuntime.builder().executor(pool).maxConcurrentAsyncRuns(2).build();
            var first = runtime.start(spec, input().build(), ignored -> {});
            try {
                entered.get(3, TimeUnit.SECONDS);
                var second = runtime.start(spec, input().build(), ignored -> {});
                assertEquals(RunStatus.RUNNING, first.status());
                assertEquals(RunStatus.PENDING, second.status());
                assertThrows(RejectedExecutionException.class,
                        () -> runtime.start(spec, input().build(), ignored -> {}));
                runtime.close();
                assertThrows(IllegalStateException.class, () -> runtime.run(spec, input().build()));
                assertThrows(IllegalStateException.class, () -> runtime.start(spec, input().build(), ignored -> {}));
                assertFalse(pool.isShutdown());
                release.complete(null);
                assertEquals(RunStatus.COMPLETED, first.await().status());
                assertEquals(RunStatus.COMPLETED, second.await().status());
                assertNotEquals(first.runId(), second.runId());
                model.assertExhausted();
            } finally {
                release.complete(null);
            }
        }
    }

    @Test
    void terminalListenerCanAdmitTheNextRunWithoutWaitingForThePreviousWorkerToExit() {
        var model = ScriptedChatModel.builder().respond(call -> {
            throw new AssertionError("worker");
        }).reply(DONE).build();
        var spec = spec(model);
        var runtime = AgentRuntime.builder().executor(Runnable::run).maxConcurrentAsyncRuns(1).build();
        var next = new AtomicReference<RunHandle>();
        var outer = new TraceContext(RunId.create(), 2);
        var scope = new TraceScope(outer);
        try (scope) {
            var first = runtime.start(spec, input().build(), event -> {
                if (event instanceof RunEvent.Terminal) {
                    next.set(runtime.start(spec, input().build(), ignored -> {}));
                }
            });
            assertEquals(Optional.of(RunFailure.WORKER_ERROR), first.await().failure());
            assertNotNull(next.get());
            assertEquals(RunStatus.COMPLETED, next.get().await().status());
            assertEquals(outer, TraceContext.current().orElseThrow());
        }
        assertTrue(TraceContext.current().isEmpty());
        model.assertExhausted();
    }

    @Test
    void theDefaultLimitIsPerRuntimeAndIncludesAllQueuedWork() {
        var queue = new ArrayDeque<Runnable>();
        var builder = AgentRuntime.builder().executor(queue::add);
        var first = builder.build();
        var second = builder.build();
        var spec = spec(ScriptedChatModel.of());
        var input = input().build();
        var handles = new ArrayList<RunHandle>();
        for (int i = 0; i < 128; i++) {
            handles.add(first.start(spec, input, ignored -> {}));
        }
        assertThrows(RejectedExecutionException.class, () -> first.start(spec, input, ignored -> {}));
        handles.add(second.start(spec, input, ignored -> {}));
        assertEquals(129, queue.size());
        handles.forEach(handle -> assertTrue(handle.cancel()));
        queue.forEach(Runnable::run);
        handles.forEach(handle -> assertEquals(RunStatus.CANCELLED, handle.await().status()));
    }

    @Test
    void aSlotOnlyBecomesAvailableAfterTheRunIsTerminalAndBeforeNotification() {
        var order = new ArrayList<String>();
        var owner = new AtomicReference<RunControl>();
        var spec = spec(ScriptedChatModel.of(DONE));
        var input = input().onEvent(event -> {
            if (event instanceof RunEvent.Terminal terminal) {
                order.add("event-" + terminal.status());
            }
        }).build();
        var run = new Run(spec, input, Session.empty(SessionKey.of(spec, input)), Telemetry.off(),
                () -> order.add("slot-" + owner.get().status()));
        owner.set(run.control);
        var result = new RunEngine().execute(run);
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals(List.of("slot-COMPLETED", "event-COMPLETED"), order);
    }

    @Test
    void acceptedSubmissionCanDeliverItsHandleAfterRuntimeClose() throws Exception {
        var submitted = new CompletableFuture<Runnable>();
        var release = new CompletableFuture<Void>();
        var model = ScriptedChatModel.of(DONE);
        var runtime = AgentRuntime.builder().executor(task -> {
            submitted.complete(task);
            release.orTimeout(4, TimeUnit.SECONDS).join();
        }).build();
        try (var callers = Executors.newSingleThreadExecutor()) {
            var submitting = callers.submit(() -> runtime.start(spec(model), input().build(), ignored -> {}));
            var command = submitted.get(3, TimeUnit.SECONDS);
            try {
                runtime.close();
                assertFalse(submitting.isDone());
                assertThrows(IllegalStateException.class, () -> runtime.run(spec(model), input().build()));
            } finally {
                release.complete(null);
            }
            var handle = submitting.get(3, TimeUnit.SECONDS);
            assertEquals(RunStatus.PENDING, handle.status());
            command.run();
            assertEquals(RunStatus.COMPLETED, handle.await().status());
            model.assertExhausted();
        }
    }
}
