package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ChildCancellationTest {
    @Test
    void aBudgetExitDrainsTheHandlerAndTheNextRunLoadsItsOwnSnapshot() {
        var entered = new CountDownLatch(1);
        var exited = new AtomicBoolean();
        var loads = new AtomicInteger();
        var pause = Tool.define("pause", "pause", Empty.class, String.class, (ctx, input) -> {
            entered.countDown();
            waitForCancellation(ctx.cancellation());
            exited.set(true);
            return "discard";
        });
        var model = ScriptedChatModel.of(delegate(true), delegate(true), ModelResponse.text("hold"),
                ModelResponse.text("done"));
        var kid = ScriptedChatModel.of(call("run", "pause"), ModelResponse.text("fresh"));
        var spec = parent(model).delegations(Delegation.to(child(kid).tools(pause).build()).inheritContext().build()).build();
        var reject = new AtomicBoolean(true);
        try (var app = AgentRuntime.builder().authorization(a -> true).contextProvider(ctx ->
                ContextSnapshot.of("", List.of("private-" + loads.incrementAndGet())))
                .tokenBudget(TokenBudget.reserveOutput(10, (m, config, input, stream) -> {
                    if (m == model && "delegate".equals(input.messages().getLast().toolCallId())
                            && reject.getAndSet(false)) {
                        awaitLatch(entered);
                        return 8190;
                    }
                    return 20;
                })).build()) {
            var request = request().build();
            var first = app.run(spec, request);
            assertTrue(exited.get());
            assertEquals(RunStatus.BUDGET_EXCEEDED, first.status());
            assertEquals(RunStatus.CANCELLED, first.children().getFirst().status());
            assertEquals(1, kid.callCount());
            assertEquals(1, model.callCount());
            var next = app.run(spec, request);
            assertEquals(RunStatus.COMPLETED, next.status());
            assertEquals(RunStatus.COMPLETED, next.children().getFirst().status());
            assertEquals(2, loads.get());
            for (int i = 0; i < 2; i++) {
                var messages = kid.calls().get(i).request().messages();
                var expected = "[Host reference data]\n" + StoredJson.write(List.of("private-" + (i + 1)));
                assertEquals(List.of(expected), messages.stream().map(m -> m.text())
                        .filter(s -> s.contains("private-")).toList());
            }
        }
        model.assertExhausted();
        kid.assertExhausted();
    }

    private enum Boundary { RESPONSE, AUTHORIZATION, ANNOTATED_AUTHORIZATION, INTERCEPTOR }

    @Test
    void aStopAtResponseAuthorizationOrInterceptorBlocksNewTools() {
        for (var boundary : Boundary.values()) {
            var paused = new CountDownLatch(1);
            var stopped = new AtomicBoolean();
            var calls = new AtomicInteger();
            class Service {
                @ToolDef(name = "probe", description = "probe")
                public String probe(Empty input) {
                    calls.incrementAndGet();
                    return "unexpected";
                }
            }
            var service = new Service();
            var tools = boundary == Boundary.ANNOTATED_AUTHORIZATION ? ToolCatalog.scan(service)
                    : ToolCatalog.of(Tool.define("probe", "probe", Empty.class, String.class,
                            (ctx, input) -> service.probe(input)));
            var kid = ScriptedChatModel.builder().respond(c -> {
                if (boundary == Boundary.RESPONSE) {
                    paused.countDown();
                    waitForCancellation(c.request().cancellation());
                    stopped.set(true);
                }
                return call("test", "probe");
            }).build();
            var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c -> {
                awaitLatch(paused);
                throw new IllegalStateException("parent failed");
            }).build();
            var target = Delegation.to(child(kid).tools(tools).build()).authorization(a -> {
                if ((boundary == Boundary.AUTHORIZATION || boundary == Boundary.ANNOTATED_AUTHORIZATION)
                        && !a.discovery()) {
                    paused.countDown();
                    waitForCancellation(a.context().cancellation());
                    stopped.set(true);
                }
                return true;
            }).beforeToolCall(a -> {
                if (boundary == Boundary.INTERCEPTOR) {
                    paused.countDown();
                    waitForCancellation(a.context().cancellation());
                    stopped.set(true);
                }
                return true;
            }).build();
            try (var app = AgentRuntime.builder().authorization(a -> true).build()) {
                var result = app.run(parent(model).delegations(target).build(), request().build());
                assertTrue(stopped.get(), boundary.name());
                assertEquals(RunFailure.MODEL_ERROR, result.failure().orElseThrow());
                assertEquals(RunStatus.CANCELLED, result.children().getFirst().status());
                assertEquals(0, calls.get());
            }
            kid.assertExhausted();
            model.assertExhausted();
        }
    }

    @Test
    void explicitWaitAndQueuedWorkStopForEitherParentSignal() {
        for (boolean external : List.of(true, false)) {
            var signal = new AtomicBoolean();
            var reading = new CountDownLatch(1);
            var active = new CountDownLatch(2);
            var exits = new AtomicInteger();
            var terminals = new CopyOnWriteArrayList<String>();
            var builder = ScriptedChatModel.builder();
            for (int i = 0; i < 2; i++) {
                builder.respond(c -> {
                    active.countDown();
                    waitForCancellation(c.request().cancellation());
                    exits.incrementAndGet();
                    return ModelResponse.text("late");
                });
            }
            var kid = builder.build();
            var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
                    task("a", "writer", "one", true), task("b", "writer", "two", true),
                    task("c", "writer", "three", true)))).respond(c -> {
                        awaitLatch(active);
                        return ModelResponse.tools(List.of(query("read", c.request().messages().getLast().text(), true)));
                    }).build();
            var spec = parent(model).delegates(child(kid).build()).build();
            var input = request().cancellation(signal::get).onChildProgress(p -> {
                if (p.event().orElse(null) instanceof RunEvent.Terminal) {
                    terminals.add("child");
                }
            }).build();
            try (var app = AgentRuntime.builder().maxParallelChildren(2).authorization(a -> true).build()) {
                var handle = app.start(spec, input, e -> {
                    if (e instanceof RunEvent.ToolStarted start && start.number() == 2) {
                        reading.countDown();
                    }
                    if (e instanceof RunEvent.Terminal) {
                        terminals.add("parent-" + exits.get());
                    }
                });
                awaitLatch(reading);
                if (external) {
                    signal.set(true);
                } else {
                    assertTrue(handle.cancel());
                }
                var result = handle.await();
                assertEquals(RunStatus.CANCELLED, result.status());
                assertEquals(List.of(1, 1, 0), result.children().stream().map(ChildRun::modelCalls).toList());
                assertTrue(result.children().stream().allMatch(c -> c.status() == RunStatus.CANCELLED));
                assertEquals(List.of("child", "child", "child", "parent-2"), terminals);
            }
            kid.assertExhausted();
            model.assertExhausted();
        }
    }

    @Test
    void recheckingAnEarlierReceiptOrInheritedSkillUsesTheReceivingWorkersSignal() {
        for (boolean skill : List.of(false, true)) {
            var driver = Thread.currentThread();
            var gated = new CountDownLatch(1);
            var observed = new AtomicBoolean();
            var model = ScriptedChatModel.builder();
            var writer = ScriptedChatModel.of(ModelResponse.text("earlier"));
            var kid = ScriptedChatModel.of();
            var target = Delegation.to(target("critic", kid).build());
            if (skill) {
                model.reply(call("learn", "guide"));
                target.inheritUserSkills("guide");
            } else {
                model.reply(delegate(true)).respond(c -> ModelResponse.tools(List.of(
                        query("read", c.request().messages().getLast().text(), true))));
                target.selectHistory(items -> items);
            }
            var planner = model.reply(ModelResponse.tools(List.of(task("review", "critic", "check", true))))
                    .respond(c -> {
                        awaitLatch(gated);
                        return ModelResponse.text("hold");
                    }).reply(ModelResponse.text("done")).build();
            var spec = parent(planner).skills(Skill.of("guide", "help", "parent guide").asUserMessage())
                    .delegations(Delegation.to(child(writer).build()).build(), target.build()).build();
            var input = request().build();
            var owner = SessionKey.of(spec, input);
            try (var app = AgentRuntime.builder().backgroundWaitTimeout(java.time.Duration.ofMillis(30))
                    .authorization(a -> {
                        if (Thread.currentThread() != driver && owner.equals(a.context().session())
                                && (skill ? "guide" : DelegationCatalog.GET_RESULT).equals(a.toolName())
                                && a.discovery() && gated.getCount() > 0) {
                            gated.countDown();
                            var signal = a.context().withoutToolAccess().cancellation();
                            waitForCancellation(signal);
                            observed.set(true);
                            signal.throwIfCancelled();
                        }
                        return true;
                    }).build()) {
                var result = app.run(spec, input);
                assertTrue(observed.get());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals("done", result.output());
                assertEquals(RunStatus.CANCELLED, result.children().getLast().status());
                if (!skill) {
                    assertEquals(RunStatus.COMPLETED, result.children().getFirst().status());
                    assertTrue(planner.calls().getLast().request().messages().stream()
                            .anyMatch(m -> "read".equals(m.toolCallId()) && "earlier".equals(m.text())));
                }
            }
            planner.assertExhausted();
            kid.assertExhausted();
        }
    }

    @Test
    void aBlockedHostSignalMustObserveParentShutdownBeforeTheIndividualCancel() throws Exception {
        var reading = new AtomicBoolean();
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var checked = new CountDownLatch(1);
        var sends = new AtomicInteger();
        var kid = ScriptedChatModel.builder().respond(c -> {
            reading.set(true);
            // The same final token read used after encoding, immediately before a transport send.
            if (!c.request().cancellation().isCancelled()) {
                sends.incrementAndGet();
            }
            checked.countDown();
            return ModelResponse.text("late");
        }).build();
        var spec = parent(ScriptedChatModel.of()).delegates(child(kid).build()).build();
        var driver = Thread.currentThread();
        var input = request().cancellation(() -> {
            if (Thread.currentThread() != driver && reading.compareAndSet(true, false)) {
                entered.countDown();
                awaitLatch(release);
            }
            return false;
        }).build();
        var run = new Run(spec, input, Session.empty(SessionKey.of(spec, input)));
        var tools = new ToolExecutor(a -> true, a -> {}, List.of(), List.of(), 1);
        var spawn = tools.discover(run).executeOne(run, 1, 1, 1, task("spawn", "writer", "draft", true));
        var task = run.children.find(assertInstanceOf(ToolResult.Success.class, spawn.result()).content());
        try (var closer = Executors.newSingleThreadExecutor()) {
            awaitLatch(entered);
            Future<List<ChildRun>> finished;
            // Hold just this child's monitor to separate the batch stop from RunControl.cancel().
            synchronized (task.control) {
                finished = closer.submit(run.children::finish);
                waitForCancellation(run.children::stopping);
                release.countDown();
                awaitLatch(checked);
            }
            assertEquals(RunStatus.CANCELLED, finished.get().getFirst().status());
            assertEquals(0, sends.get());
        } finally {
            release.countDown();
        }
        kid.assertExhausted();
    }
}
