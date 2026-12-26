package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ParallelToolsTest {
    private record Item(int n) {}

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(new RunIdentity("org", "alice")).sessionId("shared").input("go");
    }

    private static AgentRuntime.Builder builder() {
        return AgentRuntime.builder().authorization(a -> true);
    }

    private static ScriptedChatModel model(int count) {
        var calls = IntStream.rangeClosed(1, count)
                .mapToObj(n -> new ToolCall("id" + n, "read", "{\"n\":" + n + "}")).toList();
        return ScriptedChatModel.of(ModelResponse.tools(calls), ModelResponse.text("done"));
    }

    private static AgentSpec spec(ChatModel model, Tool.Handler<Item, String> handler) {
        return AgentSpec.builder().name("bot").model(model)
                .tools(Tool.define("read", "read", Item.class, String.class, handler)).build();
    }

    private static void ready(CountDownLatch latch) throws InterruptedException {
        if (!latch.await(5, TimeUnit.SECONDS)) {
            throw new IllegalStateException("Timed out at tool barrier");
        }
    }

    private static void checkGroup(ScriptedChatModel model, RunResult result, ToolResult... expected) {
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals("done", result.output());
        assertEquals(2, result.steps().size());
        var actions = IntStream.range(0, expected.length)
                .mapToObj(i -> new ToolAction("id" + (i + 1), expected[i])).toList();
        assertEquals(actions, result.steps().getFirst().toolResults());
        assertEquals(actions.stream().map(ToolAction::asMessage).toList(),
                model.calls().getLast().request().messages().stream().filter(m -> m.role() == Message.Role.TOOL).toList());
        model.assertExhausted();
    }

    @Test
    void defaultAndOneAreSerialAndTheLimitIsFrozenWhenBuilt() {
        assertThrows(IllegalArgumentException.class, () -> builder().maxParallelTools(0));
        assertThrows(IllegalArgumentException.class, () -> builder().maxParallelTools(-1));
        for (var config : List.of(builder(), builder().maxParallelTools(1))) {
            var model = model(3);
            var owner = Thread.currentThread();
            var log = new ArrayList<Integer>();
            var spec = spec(model, (context, item) -> {
                if (Thread.currentThread() != owner) {
                    throw new IllegalStateException();
                }
                log.add(item.n());
                return "ok";
            });
            try (var app = config.build()) {
                config.maxParallelTools(2);
                var result = app.run(spec, request().build());
                assertEquals(List.of(1, 2, 3), log);
                var ok = new ToolResult.Success("ok");
                checkGroup(model, result, ok, ok, ok);
            }
        }
    }

    @Test
    void refillsSlotsBeforeTheFirstFinishesAndAlwaysPairsResultsInRequestOrder() throws Exception {
        for (boolean streaming : List.of(false, true)) {
            var model = model(4);
            var firstPair = new CountDownLatch(2);
            var third = new CountDownLatch(1);
            var active = new AtomicInteger();
            var peak = new AtomicInteger();
            var finished = new CopyOnWriteArrayList<Integer>();
            var spec = spec(model, (context, item) -> {
                peak.accumulateAndGet(active.incrementAndGet(), Math::max);
                try {
                    if (item.n() <= 2) {
                        firstPair.countDown();
                        ready(firstPair);
                    }
                    if (item.n() == 1) {
                        ready(third);
                    }
                    finished.add(item.n());
                    if (item.n() == 3) {
                        third.countDown();
                    }
                    return "value" + item.n();
                } finally {
                    active.decrementAndGet();
                }
            });
            var input = request();
            if (streaming) {
                input.onText(ignored -> {});
            }
            try (var host = Executors.newSingleThreadExecutor()) {
                try (var app = builder().executor(host).maxParallelTools(2).build()) {
                    var handle = app.start(spec, input.build(), ignored -> {});
                    var result = handle.await();
                    assertEquals(2, peak.get());
                    assertEquals(0, active.get());
                    assertEquals(4, finished.size());
                    assertEquals(List.of(2, 3), finished.subList(0, 2));
                    checkGroup(model, result, new ToolResult.Success("value1"), new ToolResult.Success("value2"),
                            new ToolResult.Success("value3"), new ToolResult.Success("value4"));
                    assertTrue(model.calls().stream().allMatch(c -> c.streaming() == streaming));
                }
                assertTrue(host.submit(() -> true).get(3, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void denialAndHandlerFailureAreLocalAndInterceptorsTransformOnlyTheirOwnResults() {
        var model = model(4);
        var calls = new CopyOnWriteArrayList<Integer>();
        var spec = spec(model, (context, item) -> {
            calls.add(item.n());
            if (item.n() == 2) {
                throw new IllegalStateException("private-failure");
            }
            return "ok";
        });
        var events = new ArrayList<RunEvent>();
        try (var app = builder().maxParallelTools(2)
                .beforeToolCall(a -> !a.callId().orElseThrow().equals("id3"))
                .afterToolCall((a, v) -> v instanceof ToolResult.Failed ? new ToolResult.Failed("unavailable")
                        : new ToolResult.Success(a.callId().orElseThrow() + "-" + v.content())).build()) {
            var result = app.run(spec, request().onEvent(events::add).build());
            assertEquals(List.of(1, 2, 4), calls.stream().sorted().toList());
            checkGroup(model, result, new ToolResult.Success("id1-ok"), new ToolResult.Failed("unavailable"),
                    new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED), new ToolResult.Success("id4-ok"));
            var id = result.runId();
            for (int n : List.of(1, 2, 4)) {
                var start = new RunEvent.ToolStarted(id, 1, n);
                var end = new RunEvent.ToolFinished(id, 1, n,
                        n == 2 ? RunEvent.ToolOutcome.FAILED : RunEvent.ToolOutcome.SUCCEEDED);
                assertEquals(List.of(start, end), events.stream().filter(e -> e.equals(start) || e.equals(end)).toList());
            }
            assertEquals(3, events.stream().filter(RunEvent.ToolStarted.class::isInstance).count());
            assertEquals(3, events.stream().filter(RunEvent.ToolFinished.class::isInstance).count());
            assertTrue(events.contains(new RunEvent.ToolDenied(id, 1, 3, ToolResult.DenialCode.TOOL_DENIED)));
            assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
            assertFalse(events.toString().contains("private-"));
        }
    }

    @Test
    void rechecksAuthorityForQueuedWorkBeforeBindingAndBeforeCalling() {
        var model = model(4);
        var allowed = new AtomicBoolean(true);
        var firstPair = new CountDownLatch(2);
        var invoked = new CopyOnWriteArrayList<Integer>();
        var attempts = new CopyOnWriteArrayList<String>();
        var spec = spec(model, (context, item) -> {
            invoked.add(item.n());
            firstPair.countDown();
            ready(firstPair);
            allowed.set(false);
            return "ok";
        });
        try (var app = builder().maxParallelTools(2)
                .authorization(a -> a.discovery() || allowed.get())
                .onToolAttempt(a -> attempts.add(a.callId().orElseThrow())).build()) {
            var result = app.run(spec, request().build());
            assertEquals(List.of(1, 2), invoked.stream().sorted().toList());
            assertEquals(List.of("id1", "id2"), attempts.stream().sorted().toList());
            var ok = new ToolResult.Success("ok");
            var denied = new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED);
            checkGroup(model, result, ok, ok, denied, denied);
        }
    }

    @Test
    void aHandlerCancellationReachesPeersEvenInASynchronousRun() {
        var model = model(3);
        var firstPair = new CountDownLatch(2);
        var cancelled = new CountDownLatch(1);
        var observed = new AtomicBoolean();
        var spec = spec(model, (context, item) -> {
            firstPair.countDown();
            ready(firstPair);
            if (item.n() == 1) {
                throw new CancellationException();
            }
            ready(cancelled);
            observed.set(context.cancellation().isCancelled());
            context.cancellation().throwIfCancelled();
            return "unexpected";
        });
        try (var app = builder().maxParallelTools(2).build()) {
            var result = app.run(spec, request().onEvent(e -> {
                if (e instanceof RunEvent.ToolFinished finished && finished.position() == 1) {
                    cancelled.countDown();
                }
            }).build());
            assertTrue(observed.get());
            assertEquals(RunStatus.CANCELLED, result.status());
            assertEquals(1, model.callCount());
            var actions = result.steps().getFirst().toolResults();
            assertEquals(3, actions.size());
            assertTrue(actions.stream().allMatch(a -> a.result() instanceof ToolResult.Cancelled));
        }
    }

    @Test
    void handlerCannotWaitForItsOwnRunEvenFromAWorker() throws Exception {
        var model = model(2);
        var handle = new AtomicReference<RunHandle>();
        var published = new CountDownLatch(1);
        var rejected = new CountDownLatch(2);
        var spec = spec(model, (context, item) -> {
            ready(published);
            try {
                handle.get().await();
                return "unexpected";
            } catch (IllegalStateException selfWait) {
                rejected.countDown();
                return "ok";
            }
        });
        try (var app = builder().maxParallelTools(2).build()) {
            handle.set(app.start(spec, request().build(), ignored -> {}));
            published.countDown();
            ready(rejected);
            checkGroup(model, handle.get().await(), new ToolResult.Success("ok"), new ToolResult.Success("ok"));
        }
    }

    @Test
    void cancellationSkipsQueuedWorkButDoesNotPublishTerminalUntilRunningToolsHaveReturned() throws Exception {
        var model = model(5);
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var calls = new CopyOnWriteArrayList<Integer>();
        var events = new CopyOnWriteArrayList<RunEvent>();
        var spec = spec(model, (context, item) -> {
            calls.add(item.n());
            entered.countDown();
            ready(release);
            context.cancellation().throwIfCancelled();
            return "unexpected";
        });
        try (var app = builder().maxParallelTools(2).build()) {
            var handle = app.start(spec, request().build(), events::add);
            try {
                ready(entered);
                assertTrue(handle.cancel());
                assertEquals(RunStatus.RUNNING, handle.status());
                assertTrue(events.stream().noneMatch(RunEvent.Terminal.class::isInstance));
            } finally {
                release.countDown();
            }
            var result = handle.await();
            assertEquals(List.of(1, 2), calls.stream().sorted().toList());
            assertEquals(RunStatus.CANCELLED, result.status());
            assertEquals(1, model.callCount());
            var actions = result.steps().getFirst().toolResults();
            assertEquals(5, actions.size());
            assertTrue(actions.stream().allMatch(a -> a.result() instanceof ToolResult.Cancelled));
            assertEquals(2, events.stream().filter(RunEvent.ToolFinished.class::isInstance).count());
            assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
            assertInstanceOf(RunEvent.Terminal.class, events.getLast());
            var replay = new ArrayList<RunEvent>();
            handle.subscribe(replay::add).close();
            assertEquals(events, replay);
        }
    }

    private static void waitInCallback(CountDownLatch latch) {
        try {
            ready(latch);
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IllegalStateException(interrupted);
        }
    }

    @Test
    void aBusyListenerNeverLendsItsSpanToAQueuedSiblingEvent() {
        var store = new InMemoryTraceStore(1);
        var model = model(2);
        var observed = new ConcurrentHashMap<Integer, TraceContext>();
        var delivered = new ArrayList<Long>();
        var workerOne = new CountDownLatch(1);
        var workerTwo = new CountDownLatch(1);
        var spec = spec(model, (context, item) -> {
            observed.put(item.n(), TraceContext.current().orElseThrow());
            if (item.n() == 2) {
                workerTwo.countDown();
            }
            return "ok";
        });
        var request = request().onEvent(event -> {
            if (event instanceof RunEvent.ToolStarted start) {
                delivered.add(TraceContext.current().map(TraceContext::spanId).orElse(0L));
                if (start.position() == 1) {
                    workerOne.countDown();
                    waitInCallback(workerTwo);
                }
            }
        }).build();
        var outer = new TraceContext(RunId.create(), 99);
        var scope = new TraceScope(outer);
        try (scope; var app = builder().maxParallelTools(2).telemetry(Telemetry.metadata(store))
                .onToolAttempt(access -> {
                    if (access.callId().orElseThrow().equals("id2")) {
                        waitInCallback(workerOne);
                    }
                }).build()) {
            var result = app.run(spec, request);
            checkGroup(model, result, new ToolResult.Success("ok"), new ToolResult.Success("ok"));
            assertEquals(List.of(observed.get(1).spanId(), 0L), delivered);
            assertEquals(outer, TraceContext.current().orElseThrow());
            var spans = store.find(SessionKey.of(spec, request), result.runId()).orElseThrow().spans();
            var parent = spans.stream().filter(s -> s.kind() == TraceSpan.Kind.MODEL && s.step() == 1)
                    .findFirst().orElseThrow();
            var children = spans.stream().filter(s -> s.kind() == TraceSpan.Kind.TOOL).toList();
            assertEquals(2, children.size());
            for (var child : children) {
                assertEquals(parent.id(), child.parentId());
                assertEquals(new TraceContext(result.runId(), child.id()), observed.get(child.position()));
            }
        }
        assertTrue(TraceContext.current().isEmpty());
    }

    @Test
    void twoUsersOverlapAtTheirOwnLimitWithoutSharingHostResourcesOrThreadLocals() {
        var local = new InheritableThreadLocal<String>();
        var resource = ResourceKey.of("prefix", String.class);
        var all = new CountDownLatch(4);
        var model = new AbstractChatModel(new ModelConfig("fixture", ModelCapabilities.unknown(
                ModelCapabilities.Feature.TOOLS))) {
            @Override
            protected ModelResponse doGenerate(ModelRequest request) {
                if (request.messages().getLast().role() == Message.Role.TOOL) {
                    return ModelResponse.text(request.messages().getLast().text());
                }
                return ModelResponse.tools(List.of(new ToolCall("id1", "read", "{\"n\":1}"),
                        new ToolCall("id2", "read", "{\"n\":2}")));
            }
        };
        var spec = spec(model, (context, item) -> {
            all.countDown();
            ready(all);
            return context.identity().userId() + "-" + item.n() + "-" + local.get();
        });
        // A borrowing host can have an ambient user. Parallel workers must rely on ToolContext alone.
        local.set("private-parent");
        try (var host = Executors.newFixedThreadPool(2);
             var app = builder().executor(host).maxParallelTools(2)
                     .beforeToolCall(a -> a.context().get(resource).isPresent())
                     .afterToolCall((a, v) -> new ToolResult.Success(a.context().require(resource) + v.content()))
                     .build()) {
            var alice = app.start(spec, request().resource(resource, "A/").build(), ignored -> {});
            var bob = app.start(spec, request().identity(new RunIdentity("org", "bob")).resource(resource, "B/").build(),
                    ignored -> {});
            for (var handle : List.of(alice, bob)) {
                var prefix = handle == alice ? "A/alice-" : "B/bob-";
                var result = handle.await();
                assertEquals(prefix + "2-null", result.output());
                assertEquals(List.of(new ToolAction("id1", new ToolResult.Success(prefix + "1-null")),
                        new ToolAction("id2", new ToolResult.Success(prefix + "2-null"))),
                        result.steps().getFirst().toolResults());
            }
        } finally {
            local.remove();
        }
    }

    @Test
    void interruptingTheDriverCancelsCooperativelyAndRestoresItsInterruptAfterDrain() throws Exception {
        var model = model(3);
        var entered = new CountDownLatch(2);
        var observed = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var restored = new AtomicBoolean();
        var outcome = new AtomicReference<RunResult>();
        var spec = spec(model, (context, item) -> {
            entered.countDown();
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (!context.cancellation().isCancelled() && System.nanoTime() < end) {
                Thread.sleep(1);
            }
            observed.countDown();
            ready(release);
            context.cancellation().throwIfCancelled();
            return "unexpected";
        });
        try (var app = builder().maxParallelTools(2).build()) {
            var driver = Thread.startVirtualThread(() -> {
                outcome.set(app.run(spec, request().build()));
                restored.set(Thread.currentThread().isInterrupted());
            });
            try {
                ready(entered);
                driver.interrupt();
                ready(observed);
                assertNull(outcome.get());
            } finally {
                release.countDown();
            }
            driver.join(5000);
            assertFalse(driver.isAlive());
            assertTrue(restored.get());
            assertEquals(RunStatus.CANCELLED, outcome.get().status());
            assertEquals(3, outcome.get().steps().getFirst().toolResults().size());
        }
    }

    @Test
    void aBrokenSignalStopsInFlightPeersWithoutOverwritingFailureOrLosingSuccess() {
        for (boolean explicitThrow : List.of(false, true)) {
            var model = model(4);
            var both = new CountDownLatch(2);
            var firstDone = new CountDownLatch(1);
            var failOnce = new AtomicBoolean();
            var observed = new AtomicBoolean();
            var calls = new CopyOnWriteArrayList<Integer>();
            var events = new ArrayList<RunEvent>();
            var spec = spec(model, (context, item) -> {
                calls.add(item.n());
                both.countDown();
                ready(both);
                if (item.n() == 1) {
                    failOnce.set(true);
                    return "committed";
                }
                ready(firstDone);
                observed.set(context.cancellation().isCancelled());
                if (explicitThrow) {
                    throw new CancellationException();
                }
                context.cancellation().throwIfCancelled();
                return "unexpected";
            });
            var request = request().cancellation(() -> {
                if (failOnce.getAndSet(false)) {
                    throw new IllegalStateException("private-signal");
                }
                return false;
            }).onEvent(event -> {
                events.add(event);
                if (event instanceof RunEvent.ToolFinished finished && finished.position() == 1) {
                    firstDone.countDown();
                }
            }).build();
            try (var app = builder().maxParallelTools(2).maxConcurrentAsyncRuns(1).build()) {
                var handle = app.start(spec, request, ignored -> {});
                var result = handle.await();
                assertEquals(RunStatus.FAILED, result.status());
                assertTrue(observed.get());
                assertEquals(1, model.callCount());
                assertEquals(List.of(1, 2), calls.stream().sorted().toList());
                var failure = new ToolResult.Failed();
                assertEquals(List.of(new ToolAction("id1", new ToolResult.Success("committed")),
                        new ToolAction("id2", failure), new ToolAction("id3", failure), new ToolAction("id4", failure)),
                        result.steps().getFirst().toolResults());
                assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
                assertEquals(new RunEvent.Terminal(result.runId(), RunStatus.FAILED, 1), events.getLast());
                assertTrue(events.contains(new RunEvent.ToolFinished(result.runId(), 1, 2, RunEvent.ToolOutcome.FAILED)));
                assertFalse(events.toString().contains("private-signal"));
                assertFalse(handle.cancel());
                assertEquals("done", app.start(spec, request().build(), ignored -> {}).await().output());
            }
        }
    }

    @Test
    void fatalWorkerExitStopsItsCooperativePeerBeforeTheExecutorCloses() throws Exception {
        var model = model(3);
        var both = new CountDownLatch(2);
        var fatal = new InternalError("private-error");
        var rethrown = new AtomicReference<InternalError>();
        var exited = new CountDownLatch(1);
        var observed = new AtomicBoolean();
        var calls = new CopyOnWriteArrayList<Integer>();
        var spec = spec(model, (context, item) -> {
            calls.add(item.n());
            both.countDown();
            ready(both);
            if (item.n() == 1) {
                throw fatal;
            }
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
            while (!context.cancellation().isCancelled() && System.nanoTime() < end) {
                Thread.sleep(1);
            }
            observed.set(context.cancellation().isCancelled());
            return "done";
        });
        var events = new ArrayList<RunEvent>();
        try (var app = builder().maxParallelTools(2).executor(command -> Thread.startVirtualThread(() -> {
            try {
                command.run();
            } catch (InternalError error) {
                rethrown.set(error);
            } finally {
                exited.countDown();
            }
        })).build()) {
            var handle = app.start(spec, request().build(), events::add);
            ready(exited);
            assertTrue(observed.get());
            assertSame(fatal, rethrown.get());
            assertEquals(List.of(1, 2), calls.stream().sorted().toList());
            var result = handle.await();
            assertEquals(RunStatus.FAILED, result.status());
            assertEquals(RunFailure.WORKER_ERROR, result.failure().orElseThrow());
            assertEquals(new RunEvent.Terminal(result.runId(), RunStatus.FAILED, 0), events.getLast());
            assertFalse(events.toString().contains("private-"));
        }
    }

    @Test
    void aTransientStopFirstReadByTheHandlerIsLatchedForTheWholeRun() {
        for (boolean broken : List.of(true, false)) {
            var model = model(3);
            var both = new CountDownLatch(2);
            var secondDone = new CountDownLatch(1);
            var signal = new AtomicBoolean();
            var observed = new AtomicBoolean();
            var calls = new CopyOnWriteArrayList<Integer>();
            var diagnostics = new ArrayList<RuntimeException>();
            var failure = new IllegalStateException("private-signal");
            var spec = spec(model, (context, item) -> {
                calls.add(item.n());
                both.countDown();
                ready(both);
                if (item.n() == 2) {
                    signal.set(true);
                    context.cancellation().throwIfCancelled();
                    return "unexpected";
                }
                ready(secondDone);
                observed.set(context.cancellation().isCancelled());
                context.cancellation().throwIfCancelled();
                return "unexpected";
            });
            var input = request().cancellation(() -> {
                if (!signal.getAndSet(false)) {
                    return false;
                }
                if (broken) {
                    throw failure;
                }
                return true;
            }).onEvent(event -> {
                if (event instanceof RunEvent.ToolFinished finished && finished.position() == 2) {
                    secondDone.countDown();
                }
            }).build();
            try (var app = builder().maxParallelTools(2).diagnostics((id, e) -> diagnostics.add(e)).build()) {
                var result = app.run(spec, input);
                assertEquals(broken ? RunStatus.FAILED : RunStatus.CANCELLED, result.status());
                assertEquals(broken ? List.of(failure) : List.of(), diagnostics);
                assertTrue(observed.get());
                assertEquals(1, model.callCount());
                assertEquals(List.of(1, 2), calls.stream().sorted().toList());
                var actions = result.steps().getFirst().toolResults();
                assertEquals(3, actions.size());
                ToolResult expected = broken ? new ToolResult.Failed() : new ToolResult.Cancelled();
                assertTrue(actions.stream().allMatch(a -> expected.equals(a.result())));
            }
        }
    }
}
