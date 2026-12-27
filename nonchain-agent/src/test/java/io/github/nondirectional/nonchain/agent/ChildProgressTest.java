package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.TokenUsage;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ChildProgressTest {
    @Test
    void theParentWaitsForTheChildAndDeliversOnceWithoutReplayingItsPrivateEvents() throws Exception {
        var childRunning = new CountDownLatch(1);
        var parentAnswered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var progress = new CopyOnWriteArrayList<ChildProgress>();
        var events = new CopyOnWriteArrayList<RunEvent>();
        var model = ScriptedChatModel.of(delegate(true).withUsage(new TokenUsage(3, 1)),
                ModelResponse.text("tentative").withUsage(new TokenUsage(4, 1)),
                ModelResponse.text("final").withUsage(new TokenUsage(6, 1)));
        var kid = ScriptedChatModel.builder().respond(call -> {
            childRunning.countDown();
            awaitLatch(release);
            return ModelResponse.text("private-draft").withUsage(new TokenUsage(2, 2));
        }).build();
        var sessions = new InMemorySessionStore();
        var spec = parent(model).delegates(child(kid).build()).build();
        var input = request().onChildProgress(progress::add).build();
        try (var runtime = AgentRuntime.builder().sessionStore(sessions).authorization(access -> true).build()) {
            var handle = runtime.start(spec, input, event -> {
                events.add(event);
                if (event instanceof RunEvent.StepFinished end && end.number() == 2) {
                    parentAnswered.countDown();
                }
            });
            var key = SessionKey.of(spec, input);
            try {
                assertTrue(childRunning.await(5, TimeUnit.SECONDS));
                assertTrue(parentAnswered.await(5, TimeUnit.SECONDS));
                assertEquals(0, sessions.load(key).version());
                assertEquals(RunStatus.RUNNING, handle.status());
                assertEquals(2, model.callCount());
                assertTrue(events.stream().noneMatch(RunEvent.Terminal.class::isInstance));
            } finally {
                release.countDown();
            }
            var result = handle.await();
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals("final", result.output());
            assertEquals(new TokenUsage(15, 5), result.usage().orElseThrow());
            assertEquals(1, result.children().size());
            var link = result.children().getFirst().link();
            assertTrue(link.background());
            assertEquals(Message.toolResult("delegate", link.runId().toString()),
                    model.calls().get(1).request().messages().getLast());
            var joined = model.calls().getLast().request().messages();
            assertEquals(1, joined.stream().filter(m -> m.text().contains("private-draft")).count());
            assertEquals(Message.Role.USER, joined.getLast().role());
            assertEquals(1, sessions.load(key).version());
            assertTrue(sessions.load(key).transcript().entries().stream()
                    .noneMatch(m -> m.text().contains("private-draft") || m.text().contains("[Delegated result]")));
            assertTrue(progress.size() >= 3);
            assertTrue(progress.getFirst().event().isEmpty());
            assertTrue(progress.stream().allMatch(e -> link.equals(e.link())));
            assertEquals(new RunEvent.Started(link.runId()), progress.get(1).event().orElseThrow());
            assertEquals(new RunEvent.Terminal(link.runId(), RunStatus.COMPLETED, 1), progress.getLast().event().orElseThrow());
            assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
            assertTrue(events.stream().allMatch(event -> event.runId().equals(handle.runId())));
            assertFalse((progress.toString() + events).contains("private-draft"));
        }
        model.assertExhausted();
        kid.assertExhausted();
    }

    @Test
    void parentBudgetOrCancellationDrainsTheActiveWorkerAndPreventsAQueuedSend() throws Exception {
        for (boolean cancel : List.of(false, true)) {
            var started = new CountDownLatch(1);
            var bothSubmitted = new CountDownLatch(1);
            var observedExit = new AtomicBoolean();
            var beforeExit = new AtomicBoolean();
            var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
                    task("a", "writer", "first", true), task("b", "writer", "second", true))))
                    .respond(c -> {
                        awaitLatch(started);
                        return ModelResponse.text("provisional");
                    }).build();
            var kid = ScriptedChatModel.builder().respond(c -> {
                started.countDown();
                waitForCancellation(c.request().cancellation());
                observedExit.set(true);
                return ModelResponse.text("not delivered");
            }).build();
            var spec = parent(model).delegates(child(kid).build()).build();
            var traces = new InMemoryTraceStore(4);
            var progress = new CopyOnWriteArrayList<ChildProgress>();
            try (var runtime = AgentRuntime.builder().authorization(a -> true)
                    .telemetry(Telemetry.metadata(traces)).build()) {
                var input = request().modelCallBudget(cancel ? 3 : 2).onChildProgress(progress::add).build();
                var handle = runtime.start(spec, input, event -> {
                    if (event instanceof RunEvent.StepFinished end && end.number() == 2) {
                        bothSubmitted.countDown();
                    }
                    if (event instanceof RunEvent.Terminal && !observedExit.get()) {
                        beforeExit.set(true);
                    }
                });
                assertTrue(started.await(5, TimeUnit.SECONDS));
                assertTrue(bothSubmitted.await(5, TimeUnit.SECONDS));
                if (cancel) {
                    assertTrue(handle.cancel());
                }
                var result = handle.await();
                assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.BUDGET_EXCEEDED, result.status());
                assertTrue(observedExit.get());
                assertFalse(beforeExit.get());
                assertEquals(2, result.children().size());
                assertEquals(List.of(1, 0), result.children().stream().map(ChildRun::modelCalls).toList());
                assertTrue(result.children().stream().allMatch(c -> c.status() == RunStatus.CANCELLED));
                assertFalse(result.output().contains("not delivered"));
                var queued = result.children().getLast().link();
                var trace = traces.find(new SessionKey(OWNER, "writer", "home"), queued.runId()).orElseThrow();
                assertEquals(RunStatus.CANCELLED, trace.status());
                assertEquals(0, trace.completedSteps());
                assertEquals(1, trace.spans().size());
                assertEquals(result.runId().toString(), trace.spans().getFirst().attributes().get("parentRunId"));
                assertEquals(List.of(new RunEvent.Terminal(queued.runId(), RunStatus.CANCELLED, 0)),
                        progress.stream().filter(p -> p.link().equals(queued)).flatMap(p -> p.event().stream()).toList());
            }
            kid.assertExhausted();
        }
    }

    @Test
    void childToolWorkersCannotWaitForTheParentOnEitherTransport() throws Exception {
        for (boolean background : List.of(false, true)) {
            var ready = new CountDownLatch(1);
            var parentHandle = new AtomicReference<RunHandle>();
            var caught = new CopyOnWriteArrayList<String>();
            var tool = Tool.define("probe", "probe", Empty.class, String.class, (ctx, input) -> {
                awaitLatch(ready);
                try {
                    parentHandle.get().await();
                } catch (IllegalStateException denied) {
                    caught.add("caught");
                }
                return "ok";
            });
            var kid = ScriptedChatModel.of(ModelResponse.tools(List.of(
                    new io.github.nondirectional.nonchain.model.ToolCall("a", "probe", "{}"),
                    new io.github.nondirectional.nonchain.model.ToolCall("b", "probe", "{}"))), ModelResponse.text("ok"));
            var model = ScriptedChatModel.of(delegate(background), ModelResponse.text("answer"), ModelResponse.text("final"));
            var spec = parent(model).delegates(child(kid).tools(tool).build()).build();
            try (var runtime = AgentRuntime.builder().authorization(a -> true).maxParallelTools(2).build()) {
                parentHandle.set(runtime.start(spec, request().build(), e -> {}));
                ready.countDown();
                assertEquals(RunStatus.COMPLETED, parentHandle.get().await().status());
                assertEquals(2, caught.size());
            }
        }
    }

    @Test
    void repeatedTargetsKeepSeparateProgressEvenWhenTheListenerFails() {
        verifyProgress(false);
        verifyProgress(true);
    }

    private static void verifyProgress(boolean background) {
        var events = new CopyOnWriteArrayList<ChildProgress>();
        var kid = ScriptedChatModel.of(ModelResponse.text("first"), ModelResponse.text("next"));
        var model = background
                ? ScriptedChatModel.of(delegate(true), delegate(true), ModelResponse.text("hold"), ModelResponse.text("done"))
                : ScriptedChatModel.of(foreground(), foreground(), ModelResponse.text("done"));
        var spec = parent(model).delegates(child(kid).build()).build();
        try (var app = AgentRuntime.builder().maxParallelChildren(2).authorization(a -> true).build()) {
            var result = app.run(spec, request().onChildProgress(progress -> {
                events.add(progress);
                throw new IllegalStateException("private-listener");
            }).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals("done", result.output());
            assertEquals(2, result.children().stream().map(c -> c.link().runId()).distinct().count());
            for (int i = 0; i < 2; i++) {
                var link = result.children().get(i).link();
                assertEquals(result.runId(), link.parentRunId());
                assertEquals(i + 1, link.step());
                assertEquals(background, link.background());
                String reply = background ? link.runId().toString() : List.of("first", "next").get(i);
                assertEquals(new ToolAction("delegate", new ToolResult.Success(reply)),
                        result.steps().get(i).toolResults().getFirst());
                var own = events.stream().filter(p -> link.equals(p.link())).toList();
                assertTrue(own.getFirst().event().isEmpty());
                assertEquals(1, own.stream().filter(p -> p.event().isEmpty()).count());
                var actual = own.stream().flatMap(p -> p.event().stream()).toList();
                assertTrue(actual.stream().allMatch(e -> e.runId().equals(link.runId())));
                assertEquals(new RunEvent.Started(link.runId()), actual.getFirst());
                assertEquals(new RunEvent.Terminal(link.runId(), RunStatus.COMPLETED, 1), actual.getLast());
                assertEquals(1, actual.stream().filter(RunEvent.Terminal.class::isInstance).count());
            }
        }
        kid.assertExhausted();
        model.assertExhausted();
    }
}
