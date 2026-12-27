package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.ToolApprovalTest.*;
import static io.github.nondirectional.nonchain.agent.ToolEffect.Status.*;
import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ApprovalAuthorizationTest {
    private record Letter(String to, String body) {
        Letter {
            body = body.strip();
        }
    }

    private static Tool<Letter, String> mail(AtomicInteger sends) {
        return Tool.define("send", "send", Letter.class, String.class, (ctx, input) -> {
            sends.incrementAndGet();
            return "sent";
        }).targets("to", "alice", "bob").requiringApproval().withSideEffects();
    }

    private static ToolCall letter(String id, String to, String body) {
        return new ToolCall(id, "send", StoredJson.write(Map.of("to", to, "body", body)));
    }

    private static final ModelResponse LETTER = ModelResponse.tools(List.of(letter("a", "alice", " msg ")));

    @Test
    void onlyValidAndAuthorizedActionsAreSubmitted() {
        var attempts = new AtomicInteger();
        var sends = new AtomicInteger();
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(
                letter("a", "invalid", "draft"), new ToolCall("b", "send", "{\"to\":\"alice\"}"),
                letter("c", "alice", "raw"), letter("d", "alice", " normalized "),
                letter("e", "alice", "blocked"), letter("f", "bob", "hidden"))), ModelResponse.text("done"));
        try (var app = AgentRuntime.builder().authorization(a -> !a.target().orElse("").equals("bob")
                && !"raw".equals(a.arguments().get("body")) && !"normalized".equals(a.arguments().get("body")))
                .beforeToolCall(a -> !"blocked".equals(a.arguments().get("body")))
                .approvalHandler(item -> {
                    attempts.incrementAndGet();
                    return CompletableFuture.completedFuture(item.approve());
                }).build()) {
            var result = app.run(parent(model).tools(mail(sends)).build(), request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of(new ToolResult.Denied(TOOL_TARGET_NOT_ALLOWED), new ToolResult.Failed(),
                    new ToolResult.Denied(TOOL_DENIED), new ToolResult.Denied(TOOL_DENIED),
                    new ToolResult.Denied(TOOL_DENIED), new ToolResult.Denied(TOOL_TARGET_NOT_ALLOWED)),
                    result.steps().getFirst().toolResults().stream().map(ToolAction::result).toList());
            assertEquals(0, attempts.get());
            assertEquals(0, sends.get());
            assertTrue(result.effects().isEmpty());
        }
    }

    private enum Point { BEFORE, APPROVAL, STARTED, RECORDED }

    @Test
    void rechecksCandidateRawAndNormalizedGrantAcrossEveryBlockingBoundary() {
        for (var point : Point.values()) {
            for (var revoked : List.of("discovery", " msg ", "msg", "cancel")) {
                var sends = new AtomicInteger();
                var attempted = new AtomicInteger();
                var withdrawn = new AtomicBoolean();
                var records = new ArrayList<ToolEffect.Status>();
                var events = new ArrayList<RunEvent>();
                boolean cancelled = revoked.equals("cancel");
                var model = ScriptedChatModel.of(LETTER, ModelResponse.text("done"));
                try (var app = AgentRuntime.builder().authorization(a -> !withdrawn.get()
                        || !revoked.equals(a.discovery() ? "discovery" : a.arguments().get("body")))
                        .beforeToolCall(a -> {
                            withdrawn.set(point == Point.BEFORE);
                            return true;
                        }).approvalHandler(item -> {
                            attempted.incrementAndGet();
                            withdrawn.set(point == Point.APPROVAL);
                            return CompletableFuture.completedFuture(item.approve());
                        }).toolEffectRecorder((owner, effect) -> {
                            records.add(effect.status());
                            if (point == Point.RECORDED) {
                                withdrawn.set(true);
                            }
                        }).build()) {
                    var input = request().cancellation(() -> cancelled && withdrawn.get()).onEvent(e -> {
                        events.add(e);
                        if (point == Point.STARTED && e instanceof RunEvent.ToolStarted) {
                            withdrawn.set(true);
                        }
                    });
                    var result = app.run(parent(model).tools(mail(sends)).build(), input.build());
                    var label = point + "/" + revoked;
                    assertEquals(0, sends.get(), label);
                    assertEquals(point == Point.BEFORE ? 0 : 1, attempted.get(), label);
                    assertEquals(cancelled ? RunStatus.CANCELLED : RunStatus.COMPLETED, result.status(), label);
                    assertEquals(point == Point.RECORDED ? List.of(PENDING, NOT_STARTED) : List.of(), records, label);
                    assertEquals(point == Point.STARTED || point == Point.RECORDED,
                            events.stream().anyMatch(RunEvent.ToolStarted.class::isInstance), label);
                    if (!cancelled) {
                        var code = revoked.equals("discovery") ? TOOL_NOT_AVAILABLE : TOOL_DENIED;
                        assertEquals(new ToolResult.Denied(code), result.steps().getFirst().toolResults()
                                .getFirst().result(), label);
                    }
                }
            }
        }
    }

    private record Mutable(String[] lines, Map<String, String> routes) {
        private static final ThreadLocal<Mutable> LEAKED = new ThreadLocal<>();

        Mutable(String[] lines, Map<String, String> routes) {
            this.lines = lines;
            this.routes = new LinkedHashMap<>(routes);
            LEAKED.set(this);
        }
    }

    @Test
    void approvalDoesNotCoverChangedArraysOrMapOrderOrInvalidProjections() {
        for (var change : List.of("array", "order", "null")) {
            var sends = new AtomicInteger();
            var tool = Tool.define("send", "send", Mutable.class, String.class, (ctx, input) -> {
                sends.incrementAndGet();
                return "sent";
            }).requiringApproval();
            var call = new ToolCall("a", "send", """
                    {"lines":["draft"],"routes":{"a":"1","b":"2"}}
                    """);
            var model = ScriptedChatModel.of(ModelResponse.tools(List.of(call)), ModelResponse.text("done"));
            try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(item -> {
                var input = Mutable.LEAKED.get();
                switch (change) {
                    case "array" -> input.lines[0] = "changed";
                    case "order" -> input.routes.put("a", input.routes.remove("a"));
                    default -> input.lines[0] = null;
                }
                return CompletableFuture.completedFuture(item.approve());
            }).build()) {
                var result = app.run(parent(model).tools(tool).build(), request().build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(new ToolResult.Denied(TOOL_DENIED), result.steps().getFirst().toolResults().getFirst().result());
                assertEquals(0, sends.get());
            } finally {
                Mutable.LEAKED.remove();
            }
        }
    }

    @Test
    void sharingOneAnswerCannotAuthorizeANewPositionStepOrRun() {
        var first = new CompletableFuture<ApprovalDecision>();
        var seen = new ArrayList<ApprovalRequest>();
        var sends = new AtomicInteger();
        var more = ModelResponse.tools(List.of(letter("a", "alice", " msg "), letter("b", "bob", " msg "),
                letter("c", "alice", "different")));
        try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(item -> {
            seen.add(item);
            first.complete(item.approve());
            return first;
        }).build()) {
            for (int i = 0; i < 2; i++) {
                var model = ScriptedChatModel.of(more, LETTER, ModelResponse.text("end"));
                var result = app.run(parent(model).tools(mail(sends)).build(), request().build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(i == 0 ? 1 : 0, result.effects().size());
                assertEquals(i == 0 ? 3 : 4, result.steps().stream().flatMap(s -> s.toolResults().stream())
                        .filter(t -> new ToolResult.Denied(TOOL_AUTH_ERROR).equals(t.result())).count());
            }
        }
        assertEquals(8, seen.size());
        assertEquals(List.of(1, 2, 3, 1, 1, 2, 3, 1), seen.stream().map(ApprovalRequest::position).toList());
        assertEquals(2, seen.stream().map(ApprovalRequest::runId).distinct().count());
        assertEquals(1, sends.get());
    }

    @Test
    void anUnknownOutcomeOrBudgetExitOrSessionConflictNeverReplaysApproval() {
        for (var end : List.of("unknown", "budget", "conflict")) {
            var approvals = new AtomicInteger();
            var sends = new AtomicInteger();
            var memory = new InMemorySessionStore();
            var spec = parent(ScriptedChatModel.of(SEND, ModelResponse.text("done"))).tools(
                    Tool.define("send", "send", Empty.class, String.class, (c, input) -> {
                        sends.incrementAndGet();
                        if (end.equals("unknown")) {
                            throw new IllegalStateException("private");
                        }
                        return "sent";
                    }).withSideEffects().requiringApproval()).build();
            try (var app = AgentRuntime.builder().sessionStore(memory).authorization(a -> true).approvalHandler(item -> {
                approvals.incrementAndGet();
                if (end.equals("conflict")) {
                    memory.append(item.session(), 0, List.of(Message.user("another run")));
                }
                return CompletableFuture.completedFuture(item.approve());
            }).build()) {
                var result = app.run(spec, request().modelCallBudget(end.equals("budget") ? 1 : 2).build());
                switch (end) {
                    case "unknown" -> assertEquals(RunFailure.TOOL_OUTCOME_UNKNOWN, result.failure().orElseThrow());
                    case "budget" -> assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
                    default -> assertEquals(RunFailure.SESSION_CONFLICT, result.failure().orElseThrow());
                }
                assertEquals(end.equals("unknown") ? UNKNOWN : RETURNED, result.effects().getFirst().status());
                assertEquals(1, sends.get());
                assertEquals(1, approvals.get());
            }
        }
    }

    private record PausingMail(String body) {
        private static final ThreadLocal<Runnable> ON_READ = new ThreadLocal<>();

        @Override
        public String body() {
            var action = ON_READ.get();
            if (action != null) {
                ON_READ.remove();
                action.run();
            }
            return body;
        }
    }

    @Test
    void aStableAccessorCanBlockWhileTheApprovedGrantIsWithdrawn() {
        var reading = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var revoked = new AtomicBoolean();
        var sends = new AtomicInteger();
        var mail = Tool.define("send", "send", PausingMail.class, String.class, (ctx, input) -> {
            sends.incrementAndGet();
            return "sent";
        }).requiringApproval().withSideEffects();
        var call = new ToolCall("a", "send", "{\"body\":\"same\"}");
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(call)), ModelResponse.text("done"));
        var records = new ArrayList<ToolEffect.Status>();
        try (var app = AgentRuntime.builder().authorization(a -> a.discovery() || !revoked.get())
                .approvalHandler(item -> CompletableFuture.completedFuture(item.approve()))
                .toolEffectRecorder((owner, effect) -> {
                    records.add(effect.status());
                    if (effect.status() == PENDING) {
                        PausingMail.ON_READ.set(() -> {
                            reading.countDown();
                            awaitLatch(release);
                        });
                    }
                }).build()) {
            var handle = app.start(parent(model).tools(mail).build(), request().build(), ignored -> {});
            try {
                awaitLatch(reading);
                revoked.set(true);
            } finally {
                release.countDown();
            }
            var result = handle.await();
            assertEquals(0, sends.get());
            assertEquals(List.of(PENDING, NOT_STARTED), records);
            assertEquals(NOT_STARTED, result.effects().getFirst().status());
            assertEquals(new ToolResult.Denied(TOOL_DENIED),
                    result.steps().getFirst().toolResults().getFirst().result());
            assertEquals(RunStatus.COMPLETED, result.status());
        }
    }

    private record Amounts(float[] ratios, double[] prices) {
        private static final ThreadLocal<Amounts> BOUND = new ThreadLocal<>();

        Amounts(float[] ratios, double[] prices) {
            this.ratios = ratios;
            this.prices = prices;
            BOUND.set(this);
        }
    }

    @Test
    void approvalPreservesTheSignOfFloatingPointZerosWithoutChangingUnmarkedTools() {
        for (var mode : List.of("float", "double", "stable", "ordinary")) {
            var sends = new AtomicInteger();
            var item = new java.util.concurrent.atomic.AtomicReference<ApprovalRequest>();
            var tool = Tool.define("send", "send", Amounts.class, String.class, (ctx, input) -> {
                sends.incrementAndGet();
                return "sent";
            });
            if (!mode.equals("ordinary")) {
                tool = tool.requiringApproval();
            }
            var call = new ToolCall("a", "send", """
                    {"ratios":[0.0],"prices":[0.0]}
                    """);
            var model = ScriptedChatModel.of(ModelResponse.tools(List.of(call)), ModelResponse.text("done"));
            try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(r -> {
                item.set(r);
                if (mode.equals("float")) {
                    Amounts.BOUND.get().ratios[0] = -0.0f;
                }
                if (mode.equals("double")) {
                    Amounts.BOUND.get().prices[0] = -0.0d;
                }
                return CompletableFuture.completedFuture(r.approve());
            }).build()) {
                var result = app.run(parent(model).tools(tool).build(), request().build());
                assertEquals(RunStatus.COMPLETED, result.status());
                boolean authorized = mode.equals("ordinary") || mode.equals("stable");
                assertEquals(authorized ? 1 : 0, sends.get(), mode);
                if (mode.equals("ordinary")) {
                    assertNull(item.get());
                } else {
                    assertEquals(List.of(0.0f), item.get().arguments().get("ratios"));
                    assertEquals(List.of(0.0d), item.get().arguments().get("prices"));
                }
                if (!authorized) {
                    assertEquals(new ToolResult.Denied(TOOL_DENIED),
                            result.steps().getFirst().toolResults().getFirst().result());
                }
            } finally {
                Amounts.BOUND.remove();
            }
        }
    }
}
