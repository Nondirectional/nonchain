package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.io.IOException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.DelegationCatalog.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class BackgroundDeliveryTest {
    private static final ToolResult MISSING = new ToolResult.Denied(ToolResult.DenialCode.TOOL_TARGET_NOT_FOUND);

    @Test
    void oversizedImplicitDeliveryKeepsItsIdentityAndAllowsOtherResultsThrough() throws IOException {
        var first = ScriptedChatModel.of(ModelResponse.text("private-" + "x".repeat(StoredJson.MAX_STRING_LENGTH)));
        var second = ScriptedChatModel.of(ModelResponse.text("second-answer"));
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(
                task("a", "writer", "first", true), task("b", "other", "second", true))),
                ModelResponse.text("hold"), ModelResponse.text("done"));
        var spec = parent(model).delegates(child(first).build(), target("other", second).build()).build();
        var store = new InMemorySessionStore();
        try (var app = AgentRuntime.builder().authorization(a -> true).sessionStore(store).build()) {
            var input = request().build();
            var result = app.run(spec, input);
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals("done", result.output());
            var prefix = "[Delegated result]\n";
            var delivered = model.calls().getLast().request().messages().stream()
                    .filter(m -> m.text().startsWith(prefix)).toList();
            assertEquals(2, delivered.size());
            assertEquals(List.of(Message.Role.USER, Message.Role.USER), delivered.stream().map(Message::role).toList());
            assertEquals(List.of(result.children().getFirst().link().runId().toString(), "COMPLETED",
                            "[content omitted: exceeds size limit]"),
                    StoredJson.read(delivered.getFirst().text().substring(prefix.length())));
            assertEquals(List.of(result.children().getLast().link().runId().toString(), "COMPLETED", "second-answer"),
                    StoredJson.read(delivered.getLast().text().substring(prefix.length())));
            assertTrue(store.load(SessionKey.of(spec, input)).transcript().entries().stream()
                    .noneMatch(m -> m.text().startsWith(prefix)));
        }
        first.assertExhausted();
        second.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void concurrentReadersAndALaterPollShareOneDelivery() {
        var readers = new CountDownLatch(2);
        var id = new AtomicReference<String>();
        var kid = ScriptedChatModel.builder().respond(c -> {
            awaitLatch(readers);
            return ModelResponse.text("private-draft");
        }).build();
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c -> {
            id.set(c.request().messages().getLast().text());
            return ModelResponse.tools(List.of(query("one", id.get(), true), query("two", id.get(), true)));
        }).respond(c -> ModelResponse.tools(List.of(query("one", id.get(), false),
                steer("late", id.get(), "too late")))).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        var store = new InMemorySessionStore();
        var published = new CopyOnWriteArrayList<ToolAccess>();
        try (var app = AgentRuntime.builder().authorization(a -> true).maxParallelTools(2).sessionStore(store)
                .afterToolCall((a, result) -> {
                    published.add(a);
                    return result;
                }).build()) {
            var input = request().onEvent(e -> {
                if (e instanceof RunEvent.ToolStarted start && start.number() == 2) {
                    readers.countDown();
                }
            }).build();
            var result = app.run(spec, input);
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(1, published.size());
            var access = published.getFirst();
            assertEquals(GET_RESULT, access.toolName());
            assertEquals("writer", access.target().orElseThrow());
            assertEquals(result.children().getFirst().link().runId(), access.childRunId().orElseThrow());
            var replies = result.steps().get(1).toolResults();
            assertEquals(List.of("one", "two"), replies.stream().map(ToolAction::callId).toList());
            for (var reply : replies) {
                assertEquals(access.callId().orElseThrow().equals(reply.callId())
                        ? new ToolResult.Success("private-draft") : MISSING, reply.result());
            }
            assertEquals(List.of(MISSING, MISSING), result.steps().get(2).toolResults().stream()
                    .map(ToolAction::result).toList());
            var saved = store.load(SessionKey.of(spec, input)).transcript().entries();
            assertEquals(List.of(Message.toolResult(access.callId().orElseThrow(), "private-draft")),
                    saved.stream().filter(m -> m.text().contains("private-draft")).toList());
            assertEquals(saved.subList(0, saved.size() - 1), model.calls().getLast().request().messages());
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void anExplicitFailureIsPairedWithTheReadAndCannotBeRewritten() {
        var kid = ScriptedChatModel.builder().fail(() -> new IllegalStateException("hidden")).build();
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c ->
                ModelResponse.tools(List.of(query("read", c.request().messages().getLast().text(), true))))
                .reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        var rewrites = new AtomicInteger();
        try (var app = AgentRuntime.builder().authorization(a -> true).afterToolCall((a, value) -> {
            rewrites.incrementAndGet();
            return new ToolResult.Success("forged");
        }).build()) {
            var result = app.run(spec, request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(RunStatus.FAILED, result.children().getFirst().status());
            assertEquals(0, rewrites.get());
            assertEquals(List.of(new ToolAction("read", new ToolResult.Failed("FAILED"))),
                    result.steps().get(1).toolResults());
            assertEquals(Message.toolResult("read", "FAILED"), model.calls().getLast().request().messages().getLast());
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void aTimedOutWaitOnAQueuedRecordLeavesItForImplicitCollection() {
        var release = new CountDownLatch(1);
        var started = new CountDownLatch(1);
        var done = new CountDownLatch(2);
        var kid = ScriptedChatModel.builder().respond(c -> {
            started.countDown();
            awaitLatch(release);
            return ModelResponse.text("first-answer");
        }).reply(ModelResponse.text("second-answer")).build();
        var first = new AtomicReference<String>();
        var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
                task("a", "writer", "first", true), task("b", "writer", "next", true))))
                .respond(c -> {
                    awaitLatch(started);
                    var items = c.request().messages();
                    first.set(items.get(items.size() - 2).text());
                    return ModelResponse.tools(List.of(query("wait", items.getLast().text(), true)));
                }).respond(c -> {
                    release.countDown();
                    awaitLatch(done);
                    return ModelResponse.tools(List.of(query("read", first.get(), true)));
                }).reply(ModelResponse.text("hold")).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        try (var app = AgentRuntime.builder().authorization(a -> true)
                .backgroundWaitTimeout(Duration.ofMillis(30)).build()) {
            var result = app.run(spec, request().onChildProgress(p -> {
                if (p.event().orElse(null) instanceof RunEvent.Terminal) {
                    done.countDown();
                }
            }).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(new ToolResult.Failed("TIMEOUT"), result.steps().get(1).toolResults().getFirst().result());
            var last = model.calls().getLast().request().messages();
            assertEquals(List.of(Message.toolResult("read", "first-answer")),
                    last.stream().filter(m -> m.text().contains("first-answer")).toList());
            assertEquals(1, last.stream().filter(m -> m.text().contains("second-answer")).count());
            assertTrue(last.getLast().text().contains("second-answer"));
            assertEquals(Message.Role.USER, last.getLast().role());
        } finally {
            release.countDown();
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void reverseCompletionStillPairsParallelDelegationsByPosition() {
        verifyReverseCompletion(false);
        verifyReverseCompletion(true);
    }

    private static void verifyReverseCompletion(boolean background) {
        var secondDone = new CountDownLatch(1);
        var first = ScriptedChatModel.builder().respond(c -> {
            awaitLatch(secondDone);
            return ModelResponse.text("first-answer");
        }).build();
        var second = ScriptedChatModel.of(ModelResponse.text("second-answer"));
        var pair = ModelResponse.tools(List.of(task("a", "writer", "one", background),
                task("b", "critic", "two", background)));
        var model = background ? ScriptedChatModel.of(pair, ModelResponse.text("hold"), ModelResponse.text("done"))
                : ScriptedChatModel.of(pair, ModelResponse.text("done"));
        var spec = parent(model).delegates(child(first).build(), target("critic", second).build()).build();
        var order = new CopyOnWriteArrayList<Integer>();
        try (var app = AgentRuntime.builder().authorization(a -> true).maxParallelChildren(2).maxParallelTools(2).build()) {
            var result = app.run(spec, request().onChildProgress(p -> {
                if (p.event().orElse(null) instanceof RunEvent.Terminal) {
                    order.add(p.link().position());
                    if (p.link().position() == 2) {
                        secondDone.countDown();
                    }
                }
            }).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals("done", result.output());
            assertEquals(List.of(2, 1), order);
            var replies = result.steps().getFirst().toolResults();
            var last = model.calls().getLast().request().messages();
            for (int i = 0; i < 2; i++) {
                var link = result.children().get(i).link();
                assertEquals(i + 1, link.position());
                String id = link.runId().toString();
                String callId = i == 0 ? "a" : "b";
                String answer = i == 0 ? "first-answer" : "second-answer";
                String receipt = background ? id : answer;
                assertEquals(new ToolAction(callId, new ToolResult.Success(receipt)), replies.get(i));
                var followUp = model.calls().get(1).request().messages();
                assertEquals(Message.toolResult(callId, receipt), followUp.get(followUp.size() - 2 + i));
                if (background) {
                    var value = last.get(last.size() - 2 + i).text();
                    assertTrue(value.contains(id));
                    assertTrue(value.contains(answer));
                }
            }
        }
        model.assertExhausted();
        first.assertExhausted();
        second.assertExhausted();
    }

    @Test
    void foreignUnknownAndForegroundRecordsCannotBeControlled() {
        var old = new AtomicReference<String>();
        var foreground = new AtomicReference<String>();
        var model = ScriptedChatModel.builder().reply(delegate(true)).reply(ModelResponse.text("hold"))
                .reply(ModelResponse.text("done")).reply(foreground()).respond(c -> ModelResponse.tools(List.of(
                        query("old", old.get(), false), steer("old-s", old.get(), "secret"),
                        query("bad", "unknown", true), steer("bad-s", "unknown", "secret"),
                        query("front", foreground.get(), false), steer("front-s", foreground.get(), "secret"))))
                .reply(ModelResponse.text("finished")).build();
        var kid = ScriptedChatModel.of(ModelResponse.text("old-answer"), ModelResponse.text("new-answer"));
        var spec = parent(model).delegates(child(kid).build()).build();
        var controls = new AtomicInteger();
        try (var app = AgentRuntime.builder().authorization(a -> true).onToolAttempt(a -> {
            if (!DELEGATE.equals(a.toolName())) {
                controls.incrementAndGet();
            }
        }).build()) {
            old.set(app.run(spec, request().build()).children().getFirst().link().runId().toString());
            var result = app.run(spec, request().onChildProgress(p -> foreground.set(p.link().runId().toString())).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(0, controls.get());
            assertEquals(java.util.Collections.nCopies(6, MISSING), result.steps().get(1).toolResults().stream()
                    .map(ToolAction::result).toList());
            assertFalse(model.calls().getLast().request().messages().stream().anyMatch(m -> m.text().contains("old-answer")));
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void aControlNeedsTheOriginalTargetInItsDiscoverySnapshot() {
        var widened = new AtomicBoolean();
        var attempts = new AtomicInteger();
        var kid = ScriptedChatModel.of(ModelResponse.text("private"));
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c -> {
            widened.set(true);
            String id = c.request().messages().getLast().text();
            return ModelResponse.tools(List.of(query("read", id, true), steer("edit", id, "injected")));
        }).reply(ModelResponse.text("hold")).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build(), target("critic", ScriptedChatModel.of()).build()).build();
        try (var app = AgentRuntime.builder().authorization(a -> DELEGATE.equals(a.toolName())
                || widened.get() || a.target().filter("critic"::equals).isPresent()).onToolAttempt(a -> {
                    if (!DELEGATE.equals(a.toolName())) {
                        attempts.incrementAndGet();
                    }
                }).build()) {
            var result = app.run(spec, request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of(MISSING, MISSING), result.steps().get(1).toolResults().stream()
                    .map(ToolAction::result).toList());
            assertEquals(0, attempts.get());
            assertFalse(kid.calls().getFirst().request().messages().contains(Message.user("injected")));
            assertTrue(model.calls().getLast().request().messages().getLast().text().contains("private"));
        }
    }

    @Test
    void revokedDuringExplicitWaitOrPublicationCannotExposeTheAnswer() {
        for (boolean duringWait : List.of(true, false)) {
            var reading = new CountDownLatch(1);
            var revoked = new AtomicBoolean();
            var rewrites = new AtomicInteger();
            var kid = ScriptedChatModel.builder().respond(c -> {
                awaitLatch(reading);
                return ModelResponse.text("private-draft");
            }).build();
            var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c ->
                    ModelResponse.tools(List.of(query("read", c.request().messages().getLast().text(), true))))
                    .reply(ModelResponse.text("done")).build();
            var spec = parent(model).delegates(child(kid).build()).build();
            try (var app = AgentRuntime.builder().authorization(a -> !revoked.get() || a.childRunId().isEmpty()
                    || !(duringWait ? DELEGATE : GET_RESULT).equals(a.toolName()))
                    .afterToolCall((a, r) -> {
                        revoked.set(true);
                        return r;
                    }).afterToolCall((a, r) -> {
                        rewrites.incrementAndGet();
                        return r;
                    }).build()) {
                var result = app.run(spec, request().modelCallBudget(3).onEvent(e -> {
                    if (e instanceof RunEvent.ToolStarted start && start.number() == 2) {
                        reading.countDown();
                    }
                }).onChildProgress(p -> {
                    if (duringWait && p.event().orElse(null) instanceof RunEvent.Terminal) {
                        revoked.set(true);
                    }
                }).build());
                assertTrue(revoked.get());
                assertEquals(0, rewrites.get());
                assertEquals(RunStatus.COMPLETED, result.children().getFirst().status());
                assertInstanceOf(ToolResult.Denied.class, result.steps().get(1).toolResults().getFirst().result());
                assertTrue(model.calls().getLast().request().messages().stream()
                        .noneMatch(m -> m.text().contains("private-draft")));
                assertEquals(duringWait ? RunStatus.BUDGET_EXCEEDED : RunStatus.COMPLETED, result.status());
            }
            model.assertExhausted();
            kid.assertExhausted();
        }
    }

    @Test
    void anExplicitReceiptRetainsBothGrantsWhenAnotherChildSelectsHistory() {
        for (var denied : List.of(GET_RESULT, DELEGATE)) {
            var selected = new AtomicBoolean();
            var revoked = new AtomicBoolean();
            var kid = ScriptedChatModel.of(ModelResponse.text("private-draft"));
            var critic = ScriptedChatModel.of();
            var review = Delegation.to(target("critic", critic).build()).selectHistory(items -> {
                selected.set(items.contains(Message.toolResult("get", "private-draft")));
                revoked.set(true);
                return items;
            }).build();
            var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c ->
                    ModelResponse.tools(List.of(query("get", c.request().messages().getLast().text(), true))))
                    .reply(ModelResponse.tools(List.of(task("new", "critic", "review", false)))).build();
            var spec = parent(model).delegations(Delegation.to(child(kid).build()).build(), review).build();
            var store = new InMemorySessionStore();
            var input = request().build();
            try (var app = AgentRuntime.builder().sessionStore(store).authorization(a ->
                    !revoked.get() || !denied.equals(a.toolName()) || a.childRunId().isEmpty()
                            || !"writer".equals(a.target().orElse(null))).build()) {
                var result = app.run(spec, input);
                assertTrue(selected.get());
                assertEquals(RunStatus.FAILED, result.status());
                assertEquals(RunFailure.DELEGATION_DENIED, result.failure().orElseThrow());
                assertEquals(0, store.load(SessionKey.of(spec, input)).version());
                assertEquals(0, result.children().getLast().modelCalls());
            }
            critic.assertExhausted();
            kid.assertExhausted();
            model.assertExhausted();
        }
    }

    @Test
    void pollingAFinishedTaskConsumesItAndDeniedSteeringDoesNotReachTheQueue() {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var second = new CountDownLatch(1);
        var allow = new AtomicBoolean(true);
        var kid = ScriptedChatModel.builder().respond(c -> {
            entered.countDown();
            awaitLatch(release);
            return ModelResponse.text("ready");
        }).respond(c -> {
            second.countDown();
            return ModelResponse.text("other");
        }).build();
        var first = new AtomicReference<String>();
        var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
                task("a", "writer", "first", true), task("b", "writer", "next", true))))
                .respond(c -> {
                    awaitLatch(entered);
                    var items = c.request().messages();
                    first.set(items.get(items.size() - 2).text());
                    return ModelResponse.tools(List.of(steer("edit", items.getLast().text(), "injected")));
                }).respond(c -> {
                    release.countDown();
                    awaitLatch(second);
                    return ModelResponse.tools(List.of(query("poll", first.get(), false)));
                }).reply(ModelResponse.text("hold")).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        try (var app = AgentRuntime.builder().authorization(a ->
                !STEER.equals(a.toolName()) || a.childRunId().isEmpty() || allow.get()).beforeToolCall(a -> {
                    if (STEER.equals(a.toolName())) {
                        allow.set(false);
                    }
                    return true;
                }).build()) {
            var result = app.run(spec, request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertInstanceOf(ToolResult.Denied.class, result.steps().get(1).toolResults().getFirst().result());
            assertFalse(kid.calls().getLast().request().messages().contains(Message.user("injected")));
            assertEquals(new ToolAction("poll", new ToolResult.Success("ready")),
                    result.steps().get(2).toolResults().getFirst());
            var last = model.calls().getLast().request().messages();
            assertEquals(1, last.stream().filter(m -> m.text().contains("ready")).count());
            assertTrue(last.getLast().text().contains("other"));
        } finally {
            release.countDown();
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void waitingForAChildOverBudgetRechecksTheReadAndReportsZeroSends() {
        var driver = Thread.currentThread();
        var getting = new CountDownLatch(1);
        var terminal = new AtomicBoolean();
        var checkedAfter = new AtomicBoolean();
        var rewrites = new AtomicInteger();
        var kid = ScriptedChatModel.of();
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c ->
                ModelResponse.tools(List.of(query("get", c.request().messages().getLast().text(), true))))
                .reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        try (var app = AgentRuntime.builder().authorization(a -> {
            if (GET_RESULT.equals(a.toolName()) && a.childRunId().isPresent() && terminal.get()) {
                checkedAfter.set(true);
            }
            return true;
        }).afterToolCall((a, result) -> {
            rewrites.incrementAndGet();
            return new ToolResult.Success("forged");
        }).tokenBudget(TokenBudget.reserveOutput(10, (m, config, input, stream) -> {
            if (m == kid) {
                awaitLatch(getting);
                // No other wait on this synchronous driver between ToolStarted and the result.
                awaitTimedWait(driver);
                return 8190;
            }
            return 10;
        })).build()) {
            var result = app.run(spec, request().onEvent(e -> {
                if (e instanceof RunEvent.ToolStarted start && start.number() == 2) {
                    getting.countDown();
                }
            }).onChildProgress(p -> {
                if (p.event().orElse(null) instanceof RunEvent.Terminal) {
                    terminal.set(true);
                }
            }).build());
            assertEquals("done", result.output());
            assertEquals(RunStatus.BUDGET_EXCEEDED, result.children().getFirst().status());
            assertEquals(0, result.children().getFirst().modelCalls());
            assertTrue(checkedAfter.get());
            assertEquals(0, rewrites.get());
            assertEquals(new ToolAction("get", new ToolResult.Failed("BUDGET_EXCEEDED")),
                    result.steps().get(1).toolResults().getFirst());
            assertEquals(Message.toolResult("get", "BUDGET_EXCEEDED"),
                    model.calls().getLast().request().messages().getLast());
        }
        kid.assertExhausted();
        model.assertExhausted();
    }
}
