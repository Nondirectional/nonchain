package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.TokenUsage;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.DelegationCatalog.DELEGATE;
import static org.junit.jupiter.api.Assertions.*;

class ChildRunBudgetTest {
    @Test
    void actualChildWindowAndVisibleParentSchemaControlTheirOwnSends() {
        var model = ScriptedChatModel.of(foreground().withUsage(new TokenUsage(5, 2)),
                ModelResponse.text("done").withUsage(new TokenUsage(4, 3)));
        var kid = small();
        var forbidden = ScriptedChatModel.of();
        var spec = parent(model).delegates(child(kid).build(), target("forbidden", forbidden).build()).build();
        var measures = new ArrayList<ModelRequest>();
        var childMeasures = new ArrayList<ModelRequest>();
        var after = new AtomicInteger();
        try (var app = AgentRuntime.builder().authorization(a -> !"forbidden".equals(a.target().orElse(null)))
                .contextProvider(scope -> ContextSnapshot.of("", List.of("parent-private")))
                .afterToolCall((a, value) -> {
                    after.incrementAndGet();
                    return new ToolResult.Success("forged");
                }).tokenBudget(TokenBudget.reserveOutput(10, (m, config, input, stream) -> {
                    if (m == kid) {
                        childMeasures.add(input);
                    } else {
                        measures.add(input);
                    }
                    return 21;
                })).build()) {
            var result = app.run(spec, request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(RunStatus.BUDGET_EXCEEDED, result.children().getFirst().status());
            assertEquals(30, result.children().getFirst().contextWindow().orElseThrow());
            assertEquals(0, result.children().getFirst().modelCalls());
            assertEquals(new TokenUsage(9, 5), result.usage().orElseThrow());
            assertEquals(0, after.get());
            assertEquals(1, childMeasures.size());
            assertEquals(10, childMeasures.getFirst().maxOutputTokens());
            assertFalse(childMeasures.getFirst().messages().stream().anyMatch(m -> m.text().contains("parent-private")));
            assertEquals(2, measures.size());
            for (var input : measures) {
                var schema = input.tools().stream().filter(t -> DELEGATE.equals(t.name())).findFirst().orElseThrow();
                assertFalse(schema.description().contains("forbidden"));
                var props = (Map<?, ?>) schema.parameters().definition().get("properties");
                assertEquals(List.of("writer"), ((Map<?, ?>) props.get("target")).get("enum"));
                assertFalse(input.tools().stream().anyMatch(t -> t.parameters().definition().toString().contains("forbidden")));
            }
            var last = measures.getLast().messages().getLast();
            assertEquals(Message.toolResult("delegate", "BUDGET_EXCEEDED"), last);
            assertEquals(last, model.calls().getLast().request().messages().getLast());
        }
        model.assertExhausted();
        kid.assertExhausted();
        forbidden.assertExhausted();
    }

    @Test
    void aBackgroundWindowFailureIsAuthorizedAtDeliveryAndMeasuredAgain() {
        for (boolean revoked : List.of(true, false)) {
            var done = new AtomicBoolean();
            var checks = new AtomicInteger();
            var model = ScriptedChatModel.of(delegate(true), ModelResponse.text("provisional"));
            var kid = small();
            var measures = new ArrayList<ModelRequest>();
            var childMeasures = new ArrayList<ModelRequest>();
            var target = Delegation.to(child(kid).build()).inheritContext().build();
            var spec = parent(model).delegations(target).build();
            try (var app = AgentRuntime.builder().authorization(a -> {
                if (a.childRunId().isPresent() && done.get()) {
                    checks.incrementAndGet();
                    if (revoked) {
                        throw new IllegalArgumentException("private-policy");
                    }
                }
                return true;
            }).contextProvider(context -> ContextSnapshot.of("", List.of("opted in")))
                    .tokenBudget(TokenBudget.reserveOutput(10, (m, config, input, stream) -> {
                        if (m == kid) {
                            childMeasures.add(input);
                            return 21;
                        }
                        measures.add(input);
                        return measures.size() > 2 ? 8183 : 10;
                    })).build()) {
                var result = app.run(spec, request().onChildProgress(e -> {
                    if (e.event().orElse(null) instanceof RunEvent.Terminal) {
                        done.set(true);
                    }
                }).build());
                assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
                assertEquals(RunStatus.BUDGET_EXCEEDED, result.children().getFirst().status());
                assertEquals(1, childMeasures.size());
                assertTrue(childMeasures.getFirst().messages().stream().anyMatch(m -> m.text().contains("opted in")));
                assertTrue(checks.get() > 0);
                assertEquals(3, measures.size());
                var delivered = measures.getLast().messages().getLast();
                assertEquals(Message.Role.USER, delivered.role());
                assertTrue(delivered.text().contains(result.children().getFirst().link().runId().toString()));
                assertFalse(delivered.text().contains("private-policy"));
                assertEquals(revoked, delivered.text().contains("TOOL_AUTH_ERROR"));
                assertEquals(!revoked, delivered.text().contains("BUDGET_EXCEEDED"));
                assertEquals(2, result.steps().size());
            }
            model.assertExhausted();
            kid.assertExhausted();
        }
    }

    @Test
    void aChildSummaryOfSelectedHistoryCountsOnceAndNeverCommitsTheParentsHistory() {
        var store = new InMemorySessionStore();
        var key = new SessionKey(OWNER, "office", "home");
        var old = Message.user("history constraint");
        store.append(key, 0, List.of(old, Message.assistant("old answer")));
        var summary = ScriptedChatModel.of(ModelResponse.text("shortened").withUsage(new TokenUsage(100, 4)));
        var model = ScriptedChatModel.of(foreground().withUsage(new TokenUsage(6, 2)),
                ModelResponse.text("done").withUsage(new TokenUsage(8, 3)));
        var kid = ScriptedChatModel.of(ModelResponse.text("child").withUsage(new TokenUsage(7, 1)));
        var target = Delegation.to(child(kid).build()).resumeWith(store).selectHistory(messages -> messages)
                .modelCallBudget(2).build();
        var spec = parent(model).delegations(target).build();
        try (var app = AgentRuntime.builder().authorization(a -> true).sessionStore(store)
                .tokenBudget(TokenBudget.reserveOutput(10, (m, c, r, streaming) ->
                        m == kid && r.messages().contains(old) ? 8200 : 40))
                .contextCompactor(ContextCompactor.incremental(summary).keepRecentTurns(0)).build()) {
            var result = app.run(spec, request().modelCallBudget(2).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(2, result.children().getFirst().modelCalls());
            assertEquals(new TokenUsage(107, 5), result.children().getFirst().usage().orElseThrow());
            assertEquals(new TokenUsage(121, 10), result.usage().orElseThrow());
            assertEquals(List.of(Message.user("draft"), Message.assistant("child")),
                    store.load(new SessionKey(OWNER, "writer", "home")).transcript().entries());
            assertTrue(store.load(key).transcript().entries().contains(old));
            assertTrue(summary.calls().getFirst().request().messages().stream()
                    .anyMatch(m -> m.text().contains("history constraint")));
            assertTrue(kid.calls().getFirst().request().messages().stream()
                    .anyMatch(m -> m.text().contains("shortened")));
            assertEquals(Message.user("draft"), kid.calls().getFirst().request().messages().getLast());
        }
        model.assertExhausted();
        kid.assertExhausted();
        summary.assertExhausted();
    }

    @Test
    void aDeliveredResultIsCheckedAgainAfterParentEstimationAndBeforeCommit() {
        for (boolean atCommit : List.of(false, true)) {
            var allowed = new AtomicBoolean(true);
            var sessions = new InMemorySessionStore();
            var model = ScriptedChatModel.builder().reply(foreground()).respond(call -> {
                allowed.set(false);
                return ModelResponse.text("uncommitted answer");
            }).build();
            var kid = ScriptedChatModel.of(ModelResponse.text("private reply"));
            var spec = parent(model).delegates(child(kid).build()).build();
            var input = request().build();
            try (var runtime = AgentRuntime.builder().sessionStore(sessions)
                    .authorization(a -> a.childRunId().isEmpty() || allowed.get())
                    .tokenBudget(TokenBudget.reserveOutput(20, (m, c, r, stream) -> {
                        if (!atCommit && r.messages().contains(Message.toolResult("delegate", "private reply"))) {
                            allowed.set(false);
                        }
                        return 25;
                    })).build()) {
                var result = runtime.run(spec, input);
                assertEquals(RunStatus.FAILED, result.status());
                assertEquals(RunFailure.DELEGATION_DENIED, result.failure().orElse(null));
                assertEquals(0, sessions.load(SessionKey.of(spec, input)).version());
                assertEquals(atCommit ? 2 : 1, model.callCount());
            }
            kid.assertExhausted();
        }
    }

    @Test
    void backgroundRunIdsSurviveExcerptsAndSummariesOrStopTheRequest() {
        for (boolean summarize : List.of(false, true)) {
            var other = Tool.define("long_result", "data", Empty.class, String.class,
                    (ctx, args) -> "long".repeat(100));
            var calls = List.of(task("id", "writer", "work", true),
                    new ToolCall("data", "long_result", "{}"));
            var planner = ScriptedChatModel.of(ModelResponse.tools(calls),
                    ModelResponse.text("tentative"), ModelResponse.text("done"));
            var kid = ScriptedChatModel.of(ModelResponse.text("report"));
            var summary = ScriptedChatModel.of(ModelResponse.text("short"));
            var policy = ContextCompactor.incremental(summary);
            var spec = parent(planner).tools(other).delegates(child(kid).build()).build();
            try (var app = AgentRuntime.builder().authorization(a -> true)
                    .contextCompactor(summarize ? policy : policy.toolExcerpt(2))
                    .tokenBudget(TokenBudget.reserveOutput(10, (m, c, r, stream) -> r.messages().stream()
                            .anyMatch(msg -> "data".equals(msg.toolCallId()) && msg.text().length() > 50)
                            ? 8200 : 20)).build()) {
                var result = app.run(spec, request().build());
                assertEquals(RunStatus.COMPLETED, result.status());
                var receipt = Message.toolResult("id", result.children().getFirst().link().runId().toString());
                assertEquals(summarize ? 1 : 0, summary.callCount());
                assertTrue(planner.calls().get(1).request().messages().contains(receipt));
                assertTrue(planner.calls().getLast().request().messages().contains(receipt));
            }
            planner.assertExhausted();
        }

        var planner = ScriptedChatModel.of(delegate(true));
        var kid = ScriptedChatModel.of(ModelResponse.text("report"));
        var summary = ScriptedChatModel.of();
        var spec = parent(planner).delegates(child(kid).build()).build();
        try (var app = AgentRuntime.builder().authorization(a -> true)
                .contextCompactor(ContextCompactor.incremental(summary).toolExcerpt(2))
                .tokenBudget(TokenBudget.reserveOutput(10, (m, c, r, stream) -> r.messages().stream()
                        .anyMatch(msg -> "delegate".equals(msg.toolCallId()) && msg.text().length() > 32)
                        ? 8200 : 20)).build()) {
            assertEquals(RunStatus.BUDGET_EXCEEDED, app.run(spec, request().build()).status());
            assertEquals(1, planner.callCount());
            assertEquals(0, summary.callCount());
        }
    }

    @Test
    void aUuidFromAnOrdinaryToolCanStillBeShortened() {
        for (boolean withDelegates : List.of(false, true)) {
            var uuid = java.util.UUID.randomUUID().toString();
            var lookup = Tool.define("lookup", "lookup", Empty.class, String.class, (ctx, input) -> uuid);
            var planner = ScriptedChatModel.of(call("id", "lookup"), ModelResponse.text("done"));
            var parent = parent(planner).tools(lookup);
            if (withDelegates) {
                parent.delegates(child(ScriptedChatModel.of()).build());
            }
            try (var app = AgentRuntime.builder().authorization(a -> true)
                    .contextCompactor(ContextCompactor.incremental(ScriptedChatModel.of()).toolExcerpt(2))
                    .tokenBudget(TokenBudget.reserveOutput(10, (m, c, r, stream) ->
                            r.messages().getLast().text().equals(uuid) ? 8200 : 20)).build()) {
                var result = app.run(parent.build(), request().build());
                assertEquals(RunStatus.COMPLETED, result.status());
                var abbreviated = planner.calls().getLast().request().messages().getLast();
                assertEquals("id", abbreviated.toolCallId());
                assertTrue(abbreviated.text().contains("excerpt"));
                assertEquals(new ToolResult.Success(uuid), result.steps().getFirst().toolResults().getFirst().result());
            }
        }
    }

    private static ScriptedChatModel small() {
        return ScriptedChatModel.builder().config(new ModelConfig("writer",
                ModelCapabilities.of(30, 15, ModelCapabilities.Feature.values()))).build();
    }

    @Test
    void steeringCountsBeforeTheNextBackgroundSend() {
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var tool = Tool.define("pause", "pause", Empty.class, String.class, (ctx, value) -> {
            entered.countDown();
            awaitLatch(release);
            return "done";
        });
        var kid = ScriptedChatModel.of(call("a", "pause"));
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c -> {
            awaitLatch(entered);
            return ModelResponse.tools(List.of(steer("edit", c.request().messages().getLast().text(), "extra")));
        }).reply(ModelResponse.text("hold")).reply(ModelResponse.text("final")).build();
        var spec = parent(model).delegates(child(kid).tools(tool).build()).build();
        var measured = new ArrayList<ModelRequest>();
        try (var app = AgentRuntime.builder().authorization(a -> true).afterToolCall((a, result) -> {
            if (DelegationCatalog.STEER.equals(a.toolName())) {
                release.countDown();
            }
            return result;
        }).tokenBudget(TokenBudget.reserveOutput(10, (m, config, input, stream) -> {
            if (m == kid) {
                measured.add(input);
                if (input.messages().contains(Message.user("extra"))) {
                    return 8190;
                }
            }
            return 20;
        })).build()) {
            var result = app.run(spec, request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(RunStatus.BUDGET_EXCEEDED, result.children().getFirst().status());
            assertEquals(1, result.children().getFirst().modelCalls());
            assertEquals(2, measured.size());
            assertEquals(Message.user("extra"), measured.getLast().messages().getLast());
            assertTrue(model.calls().getLast().request().messages().getLast().text().contains("BUDGET_EXCEEDED"));
        } finally {
            release.countDown();
        }
        kid.assertExhausted();
        model.assertExhausted();
    }
}
