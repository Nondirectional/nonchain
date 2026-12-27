package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.TokenUsage;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.RunStatus.*;
import static org.junit.jupiter.api.Assertions.*;

class ChildRunTest {
    @Test
    void sharedModelAndOverriddenModelAreRoutedByTheExactTargetAndCallPosition() {
        for (boolean streaming : List.of(false, true)) {
            var shared = ScriptedChatModel.of(ModelResponse.tools(List.of(task("b", "critic", "check", false),
                            task("a", "writer", "draft", false))).withUsage(new TokenUsage(7, 2)),
                    ModelResponse.text("draft result").withUsage(new TokenUsage(3, 4)),
                    ModelResponse.text("final").withUsage(new TokenUsage(17, 2)));
            var dedicated = ScriptedChatModel.of(ModelResponse.text("comment").withUsage(new TokenUsage(1, 2)));
            var spec = parent(shared).delegates(child(shared).build(), target("critic", dedicated).build()).build();
            var input = request();
            if (streaming) {
                input.onText(ignored -> {});
            }
            try (var runtime = AgentRuntime.builder().authorization(access -> true).build()) {
                var result = runtime.run(spec, input.build());
                assertEquals(COMPLETED, result.status());
                assertEquals("final", result.output());
                assertEquals(2, result.steps().size());
                assertEquals(2, result.children().size());
                assertEquals(new TokenUsage(28, 10), result.usage().orElseThrow());
                assertEquals(List.of(new ToolAction("b", new ToolResult.Success("comment")),
                        new ToolAction("a", new ToolResult.Success("draft result"))), result.steps().getFirst().toolResults());
                assertEquals(Message.user("check"), dedicated.calls().getFirst().request().messages().getLast());
                assertEquals(Message.user("draft"), shared.calls().get(1).request().messages().getLast());
                assertEquals(List.of(Message.toolResult("b", "comment"), Message.toolResult("a", "draft result")),
                        shared.calls().getLast().request().messages().subList(2, 4));
                for (int i = 0; i < 2; i++) {
                    var child = result.children().get(i);
                    assertEquals(COMPLETED, child.status());
                    assertEquals(1, child.modelCalls());
                    assertEquals(8192, child.contextWindow().orElseThrow());
                    assertEquals(new ChildLink(result.runId(), child.link().runId(), 1, i + 1, false), child.link());
                }
                assertNotEquals(result.children().getFirst().link().runId(), result.children().getLast().link().runId());
                assertEquals(new TokenUsage(1, 2), result.children().getFirst().usage().orElseThrow());
                assertThrows(UnsupportedOperationException.class, () -> result.children().clear());
            }
            assertTrue(shared.calls().stream().allMatch(c -> c.streaming() == streaming));
            assertEquals(streaming, dedicated.calls().getFirst().streaming());
            shared.assertExhausted();
            dedicated.assertExhausted();
        }
    }

    @Test
    void childStopsTransferOnlyTheirStatusAndKeepTheParentCallPaired() {
        for (var status : List.of(STEP_LIMIT_REACHED, BUDGET_EXCEEDED, FAILED, CANCELLED)) {
            var after = new AtomicInteger();
            var model = ScriptedChatModel.of(foreground().withUsage(new TokenUsage(3, 1)),
                    ModelResponse.text("answer").withUsage(new TokenUsage(4, 1)));
            var kid = switch (status) {
                case STEP_LIMIT_REACHED -> ScriptedChatModel.of(new ModelResponse("private partial", "",
                        List.of(new ToolCall("action", "absent", "{}")), StopReason.TOOL_CALLS,
                        Optional.of(new TokenUsage(1, 1))));
                case FAILED -> ScriptedChatModel.builder().fail(() -> new IllegalStateException("private")).build();
                case CANCELLED -> ScriptedChatModel.builder().fail(() -> new CancellationException("private")).build();
                case BUDGET_EXCEEDED -> ScriptedChatModel.of();
                default -> throw new AssertionError();
            };
            var agent = child(kid).maxSteps(1).graceTurns(0).build();
            var definition = Delegation.to(agent).modelCallBudget(status == BUDGET_EXCEEDED ? 0 : 2).build();
            try (var runtime = AgentRuntime.builder().authorization(a -> true).afterToolCall((a, value) -> {
                after.incrementAndGet();
                return new ToolResult.Success("forged");
            }).build()) {
                var result = runtime.run(parent(model).delegations(definition).build(), request().build());
                assertEquals(COMPLETED, result.status());
                assertEquals("answer", result.output());
                var child = result.children().getFirst();
                assertEquals(status, child.status());
                assertEquals(kid.callCount(), child.modelCalls());
                assertEquals(0, after.get());
                assertEquals(List.of(new ToolAction("delegate", new ToolResult.Failed(status.name()))),
                        result.steps().getFirst().toolResults());
                assertEquals(Message.toolResult("delegate", status.name()),
                        model.calls().getLast().request().messages().getLast());
                if (status == BUDGET_EXCEEDED) {
                    assertEquals(Optional.of(new TokenUsage(7, 2)), result.usage());
                } else if (status == STEP_LIMIT_REACHED) {
                    assertEquals(new TokenUsage(8, 3), result.usage().orElseThrow());
                } else {
                    assertTrue(result.usage().isEmpty());
                }
            }
            kid.assertExhausted();
            model.assertExhausted();
        }
    }

    @Test
    void uncertainChildEffectsStopTheTreeAndKeepTheirOriginalReceipt() {
        for (boolean background : List.of(true, false)) {
            for (boolean recording : List.of(true, false)) {
                var calls = new AtomicInteger();
                var model = ScriptedChatModel.of(delegate(background), ModelResponse.text("tentative"));
                var kid = ScriptedChatModel.of(call("charge", "book"));
                var effects = new java.util.concurrent.CopyOnWriteArrayList<ToolEffect>();
                var owners = new java.util.concurrent.CopyOnWriteArrayList<SessionKey>();
                var tool = Tool.define("book", "book", Empty.class, String.class, (ctx, args) -> {
                    calls.incrementAndGet();
                    if (!recording) {
                        throw new IllegalArgumentException("unconfirmed");
                    }
                    return "receipt";
                }).withSideEffects();
                var spec = parent(model).delegates(child(kid).tools(tool).build()).build();
                var sessions = new InMemorySessionStore();
                try (var runtime = AgentRuntime.builder().sessionStore(sessions).authorization(a -> true)
                        .toolEffectRecorder((owner, receipt) -> {
                            effects.add(receipt);
                            owners.add(owner);
                            if (recording && receipt.status() == ToolEffect.Status.RETURNED) {
                                throw new IllegalStateException("offline");
                            }
                        }).build()) {
                    var result = runtime.run(spec, request().build());
                    assertEquals(FAILED, result.status());
                    assertEquals(recording ? RunFailure.EFFECT_RECORD_ERROR : RunFailure.TOOL_OUTCOME_UNKNOWN,
                            result.failure().orElseThrow());
                    assertEquals(1, calls.get());
                    assertTrue(result.effects().isEmpty());
                    var child = result.children().getFirst();
                    assertEquals(FAILED, child.status());
                    assertEquals(List.of(ToolEffect.Status.PENDING, recording ? ToolEffect.Status.RETURNED
                            : ToolEffect.Status.UNKNOWN), effects.stream().map(ToolEffect::status).toList());
                    assertTrue(effects.stream().allMatch(e -> child.link().runId().equals(e.runId())));
                    assertEquals(effects.getFirst().idempotencyKey(), effects.getLast().idempotencyKey());
                    assertTrue(owners.stream().allMatch(owner -> owner.equals(new SessionKey(OWNER, "writer", "home"))));
                    assertEquals(0, sessions.load(new SessionKey(OWNER, "office", "home")).version());
                }
                kid.assertExhausted();
            }
        }
    }

    @Test
    void unknownOrOverflowingChildUsageCannotBecomeAZero() {
        for (var answer : List.of(ModelResponse.text("child"),
                ModelResponse.text("child").withUsage(new TokenUsage(0, Long.MAX_VALUE)))) {
            var model = ScriptedChatModel.of(foreground().withUsage(new TokenUsage(1, 1)), answer,
                    ModelResponse.text("ok").withUsage(new TokenUsage(3, 2)));
            var agent = parent(model).delegates(child(model).build()).build();
            try (var app = AgentRuntime.builder().authorization(a -> true).build()) {
                var result = app.run(agent, request().build());
                assertEquals(COMPLETED, result.status());
                assertEquals(answer.usage(), result.children().getFirst().usage());
                assertTrue(result.usage().isEmpty());
            }
            model.assertExhausted();
        }
    }
}
