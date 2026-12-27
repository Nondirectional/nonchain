package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.github.nondirectional.nonchain.agent.DelegationCatalog.*;
import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class BackgroundQueueTest {
    @Test
    void limitsArePositiveAndRepresentableInNanos() {
        var builder = AgentRuntime.builder();
        assertThrows(IllegalArgumentException.class, () -> builder.maxParallelChildren(0));
        assertThrows(IllegalArgumentException.class, () -> builder.maxParallelChildren(-1));
        assertThrows(IllegalArgumentException.class, () -> builder.backgroundWaitTimeout(Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> builder.backgroundWaitTimeout(Duration.ofNanos(-1)));
        assertThrows(IllegalArgumentException.class, () -> builder.backgroundWaitTimeout(Duration.ofSeconds(Long.MAX_VALUE)));
        assertThrows(NullPointerException.class, () -> builder.backgroundWaitTimeout(null));
    }

    @Test
    void eachParentHasItsOwnSerialQueue() {
        var both = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var scripts = ScriptedChatModel.builder();
        for (int i = 0; i < 2; i++) {
            scripts.respond(c -> {
                both.countDown();
                awaitLatch(release);
                return ModelResponse.text("first");
            });
        }
        var kid = scripts.reply(ModelResponse.text("next")).reply(ModelResponse.text("next")).build();
        var pair = ModelResponse.tools(List.of(task("a", "writer", "first", true), task("b", "writer", "next", true)));
        var model = ScriptedChatModel.of(pair, pair, ModelResponse.text("hold"), ModelResponse.text("hold"),
                ModelResponse.text("done"), ModelResponse.text("done"));
        var spec = parent(model).delegates(child(kid).build()).build();
        var submitted = new CountDownLatch(2);
        var input = request().onEvent(e -> {
            if (e instanceof RunEvent.StepFinished end && end.number() == 1) {
                submitted.countDown();
                awaitLatch(submitted);
            }
        }).build();
        try (var runtime = AgentRuntime.builder().authorization(a -> true).build()) {
            var one = runtime.start(spec, input, e -> {});
            var two = runtime.start(spec, input, e -> {});
            try {
                awaitLatch(submitted);
                awaitLatch(both);
                assertEquals(List.of("first", "first"), kid.calls().stream()
                        .map(c -> c.request().messages().getLast().text()).toList());
            } finally {
                release.countDown();
            }
            for (var handle : List.of(one, two)) {
                assertEquals(RunStatus.COMPLETED, handle.await().status());
                assertEquals(2, handle.await().children().size());
            }
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void twoSlotsRefillInFifoOrderEvenWhileOneWorkerIsBusy() {
        var starts = new CopyOnWriteArrayList<String>();
        var firstPair = new CountDownLatch(2);
        var releases = List.of(new CountDownLatch(1), new CountDownLatch(1), new CountDownLatch(1));
        var replacements = List.of(new CountDownLatch(1), new CountDownLatch(1));
        var builder = ScriptedChatModel.builder();
        for (int i = 0; i < 4; i++) {
            builder.respond(call -> {
                var task = call.request().messages().getLast().text();
                starts.add(task);
                int slot = Integer.parseInt(task);
                if (slot < 2) {
                    firstPair.countDown();
                } else {
                    replacements.get(slot - 2).countDown();
                }
                if (slot < 3) {
                    awaitLatch(releases.get(slot));
                }
                return ModelResponse.text("done-" + slot);
            });
        }
        var kid = builder.build();
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(task("a", "writer", "0", true),
                task("b", "writer", "1", true), task("c", "writer", "2", true), task("d", "writer", "3", true))),
                ModelResponse.text("hold"), ModelResponse.text("done"));
        var spec = parent(model).delegates(child(kid).build()).build();
        try (var runtime = AgentRuntime.builder().authorization(a -> true).maxParallelChildren(2).build()) {
            var handle = runtime.start(spec, request().build(), e -> {});
            try {
                awaitLatch(firstPair);
                assertEquals(List.of("0", "1"), starts.stream().sorted().toList());
                releases.get(1).countDown();
                awaitLatch(replacements.getFirst());
                assertEquals(List.of("2"), starts.subList(2, starts.size()));
                releases.get(2).countDown();
                awaitLatch(replacements.getLast());
                assertEquals(List.of("2", "3"), starts.subList(2, starts.size()));
            } finally {
                releases.forEach(CountDownLatch::countDown);
            }
            assertEquals(RunStatus.COMPLETED, handle.await().status());
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void oneDeadlinePreservesFinishedWorkStopsTheQueueAndAllowsANewBatch() {
        var busy = new CountDownLatch(1);
        var exited = new AtomicBoolean();
        var kid = ScriptedChatModel.builder().reply(ModelResponse.text("kept")).respond(c -> {
            busy.countDown();
            waitForCancellation(c.request().cancellation());
            exited.set(true);
            return ModelResponse.text("late");
        }).reply(ModelResponse.text("new-result")).build();
        var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
                task("a", "writer", "first", true), task("b", "writer", "active", true),
                task("c", "writer", "queued", true), task("d", "writer", "last", true))))
                .respond(c -> {
                    awaitLatch(busy);
                    return ModelResponse.text("hold");
                }).respond(c -> {
                    if (!exited.get()) {
                        throw new AssertionError("Previous batch still running");
                    }
                    return delegate(true);
                }).reply(ModelResponse.text("hold")).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        var progress = new CopyOnWriteArrayList<ChildProgress>();
        try (var runtime = AgentRuntime.builder().authorization(a -> true)
                .backgroundWaitTimeout(Duration.ofMillis(100)).build()) {
            var result = runtime.run(spec, request().onChildProgress(progress::add).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of(1, 1, 0, 0, 1), result.children().stream().map(ChildRun::modelCalls).toList());
            assertEquals(List.of(RunStatus.COMPLETED, RunStatus.CANCELLED, RunStatus.CANCELLED,
                    RunStatus.CANCELLED, RunStatus.COMPLETED), result.children().stream().map(ChildRun::status).toList());
            for (var child : result.children().subList(2, 4)) {
                var events = progress.stream().filter(p -> p.link().equals(child.link()))
                        .flatMap(p -> p.event().stream()).toList();
                assertEquals(List.of(new RunEvent.Terminal(child.link().runId(), RunStatus.CANCELLED, 0)), events);
            }
            var joined = model.calls().get(2).request().messages();
            assertTrue(joined.get(joined.size() - 4).text().contains("kept"));
            assertTrue(joined.stream().noneMatch(m -> m.text().contains("late")));
            assertTrue(model.calls().getLast().request().messages().getLast().text().contains("new-result"));
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void schemasRequireEligibleTargetsForEachControl() {
        var kid = child(ScriptedChatModel.of()).build();
        var critic = target("critic", ScriptedChatModel.of()).build();
        var model = ScriptedChatModel.of(ModelResponse.text("empty"), ModelResponse.text("limited"),
                ModelResponse.text("all"), ModelResponse.text("denied"));
        var spec = parent(model).delegates(kid, critic).build();
        try (var limited = AgentRuntime.builder().authorization(a ->
                !STEER.equals(a.toolName()) && a.target().filter("writer"::equals).isPresent()).build();
             var all = AgentRuntime.builder().authorization(a -> true).build();
             var none = AgentRuntime.builder().authorization(a -> !DELEGATE.equals(a.toolName())).build()) {
            all.run(parent(model).build(), request().build());
            limited.run(spec, request().build());
            all.run(spec, request().build());
            none.run(spec, request().build());
        }
        var calls = model.calls();
        assertTrue(calls.getFirst().request().tools().isEmpty());
        assertTrue(calls.getLast().request().tools().isEmpty());
        var visible = calls.get(1).request().tools();
        assertEquals(List.of(DELEGATE, GET_RESULT), visible.stream().map(t -> t.name()).toList());
        assertFalse(visible.stream().anyMatch(t -> t.description().contains("critic")));
        var tools = calls.get(2).request().tools();
        assertEquals(List.of(DELEGATE, GET_RESULT, STEER), tools.stream().map(t -> t.name()).toList());
        var fields = (java.util.Map<?, ?>) tools.getFirst().parameters().definition().get("properties");
        assertTrue(fields.containsKey("background"));
        var read = tools.get(1).parameters().definition();
        assertEquals(List.of("runId"), read.get("required"));
        assertTrue(((java.util.Map<?, ?>) read.get("properties")).containsKey("waitForCompletion"));
        assertEquals(List.of("runId", "message"), tools.getLast().parameters().definition().get("required"));
        model.assertExhausted();
    }

    @Test
    void steeringPendingAndRunningTasksIsAppliedOnceToTheRightStep() {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var kid = ScriptedChatModel.builder().respond(c -> {
            entered.countDown();
            awaitLatch(release);
            return ModelResponse.text("first attempt");
        }).reply(ModelResponse.text("corrected")).reply(ModelResponse.text("second")).build();
        var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
                task("a", "writer", "first", true), task("b", "writer", "next", true))))
                .respond(c -> {
                    awaitLatch(entered);
                    var items = c.request().messages();
                    String first = items.get(items.size() - 2).text();
                    String second = items.getLast().text();
                    return ModelResponse.tools(List.of(query("poll-a", first, false), query("poll-b", second, false),
                            steer("invalid", second, " "), steer("running", first, "edit"), steer("queued", second, "note")));
                }).respond(c -> {
                    release.countDown();
                    return ModelResponse.text("hold");
                }).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        try (var runtime = AgentRuntime.builder().authorization(a -> true).build()) {
            var result = runtime.run(spec, request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            var controls = result.steps().get(1).toolResults();
            assertEquals(List.of(new ToolResult.Success("RUNNING"), new ToolResult.Success("PENDING"),
                    new ToolResult.Failed(), new ToolResult.Success("ACCEPTED"), new ToolResult.Success("ACCEPTED")),
                    controls.stream().map(ToolAction::result).toList());
            var inputs = kid.calls().stream().map(c -> c.request().messages().stream()
                    .filter(m -> m.role() == io.github.nondirectional.nonchain.model.Message.Role.USER)
                    .map(m -> m.text()).toList()).toList();
            assertEquals(List.of(List.of("first"), List.of("first", "edit"), List.of("next", "note")), inputs);
            assertEquals(List.of(2, 1), result.children().stream().map(ChildRun::modelCalls).toList());
        } finally {
            release.countDown();
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void aBatchWithNoStartedChildTimesOutAndClosesAdmissionBeforeCallbacks() {
        var gated = new CountDownLatch(1);
        var queuedStopped = new CountDownLatch(1);
        var observed = new AtomicBoolean();
        var driver = Thread.currentThread();
        var kid = ScriptedChatModel.of();
        var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
                task("one", "writer", "first", true), task("two", "writer", "next", true))))
                .respond(c -> {
                    awaitLatch(gated);
                    return ModelResponse.text("hold");
                }).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        var events = new CopyOnWriteArrayList<RunEvent>();
        try (var app = AgentRuntime.builder().backgroundWaitTimeout(Duration.ofMillis(30)).authorization(a -> {
            if (a.childRunId().isPresent() && Thread.currentThread() != driver) {
                gated.countDown();
                awaitLatch(queuedStopped);
                observed.set(true);
            }
            return true;
        }).build()) {
            var result = app.run(spec, request().onChildProgress(p -> p.event().ifPresent(event -> {
                events.add(event);
                if (p.link().position() == 2 && event instanceof RunEvent.Terminal) {
                    queuedStopped.countDown();
                }
            })).build());
            assertTrue(observed.get());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(2, events.size());
            assertTrue(events.stream().allMatch(e -> e instanceof RunEvent.Terminal end
                    && end.status() == RunStatus.CANCELLED));
            assertTrue(result.children().stream().allMatch(child -> child.modelCalls() == 0));
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void aBlockedParentGrantOnTheWorkerObservesTimeoutAndBudgetExit() {
        for (boolean budget : List.of(false, true)) {
            var driver = Thread.currentThread();
            var gated = new CountDownLatch(1);
            var stopped = new AtomicBoolean();
            var kid = ScriptedChatModel.of();
            var events = new CopyOnWriteArrayList<RunEvent>();
            var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c -> {
                awaitLatch(gated);
                return ModelResponse.text("hold");
            });
            if (!budget) {
                model.reply(ModelResponse.text("done"));
            }
            var planner = model.build();
            var spec = parent(planner).delegates(child(kid).build()).build();
            try (var app = AgentRuntime.builder().backgroundWaitTimeout(Duration.ofMillis(30)).authorization(a -> {
                if (Thread.currentThread() != driver && a.childRunId().isPresent() && gated.getCount() > 0) {
                    gated.countDown();
                    waitForCancellation(a.context().cancellation());
                    stopped.set(true);
                    a.context().cancellation().throwIfCancelled();
                }
                return true;
            }).build()) {
                var result = app.run(spec, request().modelCallBudget(budget ? 2 : 3)
                        .onChildProgress(p -> p.event().ifPresent(events::add)).build());
                assertTrue(stopped.get());
                assertEquals(budget ? RunStatus.BUDGET_EXCEEDED : RunStatus.COMPLETED, result.status());
                var link = result.children().getFirst().link();
                assertEquals(List.of(new RunEvent.Terminal(link.runId(), RunStatus.CANCELLED, 0)), events);
                if (!budget) {
                    assertTrue(planner.calls().getLast().request().messages().getLast().text().contains("CANCELLED"));
                }
            }
            planner.assertExhausted();
            kid.assertExhausted();
        }
    }
}
