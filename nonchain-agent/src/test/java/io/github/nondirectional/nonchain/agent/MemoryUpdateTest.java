package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.PersonalDataPolicy.Operation.*;
import static io.github.nondirectional.nonchain.agent.PersonalTestContext.*;
import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static org.junit.jupiter.api.Assertions.*;

class MemoryUpdateTest {
    private static final ResourceKey<LongTermMemory> KEY = ResourceKey.of("secret-memory", LongTermMemory.class);
    private static final PersonalContext PERSONAL = PersonalContext.builder().memory(KEY, "drink", "color").build();

    private static ToolCall remember(String id, String key, long expected, String text) {
        return new ToolCall(id, "remember", """
                {"key":"%s","expectedVersion":%d,"text":"%s"}
                """.formatted(key, expected, text));
    }

    private static ToolCall forget(long expected) {
        return new ToolCall("remove", "forget", """
                {"key":"drink","expectedVersion":%d}
                """.formatted(expected));
    }

    private static AgentSpec agent(ChatModel model) {
        return AgentSpec.builder().model(model).name(HOME.agentId())
                .tools(PERSONAL.rememberTool(), PERSONAL.forgetTool()).build();
    }

    private static RunRequest.Builder input(LongTermMemory memory) {
        return RunRequest.builder().identity(ALICE).sessionId("home").input("secret-question").resource(KEY, memory);
    }

    private static ModelResponse calls(ToolCall... calls) {
        return ModelResponse.tools(List.of(calls));
    }

    @Test
    void schemaOnlyIncludesGrantedTargetsAndBothPolicyLayersCanIndependentlyDeny() {
        var writes = new AtomicInteger();
        var events = new ArrayList<RunEvent>();
        var after = new AtomicInteger();
        var memory = LongTermMemory.inMemory((ctx, op, name) -> {
            if (op == REMEMBER) {
                writes.incrementAndGet();
                throw new IllegalStateException("secret-consent");
            }
            return op == RECALL;
        });
        var model = ScriptedChatModel.of(calls(remember("a", "color", 0, "red"),
                remember("b", "drink", 0, "unapproved"), remember("c", "drink", 0, "tea"), forget(0)),
                ModelResponse.text("done"));
        try (var app = AgentRuntime.builder().contextProvider(PERSONAL)
                .authorization(access -> access.toolName().equals("remember") && access.target().orElseThrow().equals("drink")
                        && (access.discovery() || access.arguments().get("text").equals("tea")))
                .afterToolCall((access, result) -> {
                    after.incrementAndGet();
                    return new ToolResult.Success("unexpected rewrite");
                }).build()) {
            var result = app.run(agent(model), input(memory).onEvent(events::add).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(4, events.stream().filter(RunEvent.ToolDenied.class::isInstance).count());
            assertEquals(1, writes.get());
            assertEquals(0, after.get());
            assertEquals(1, result.effects().size());
            assertEquals(ToolEffect.Status.RETURNED, result.effects().getFirst().status());
            assertEquals(0, memory.recall(editor(HOME), "drink").version());
            assertEquals(0, memory.recall(editor(HOME), "color").version());
            assertEquals(List.of(TOOL_TARGET_NOT_ALLOWED, TOOL_DENIED, TOOL_AUTH_ERROR, TOOL_NOT_AVAILABLE),
                    result.steps().getFirst().toolResults().stream().map(action ->
                            assertInstanceOf(ToolResult.Denied.class, action.result()).code()).toList());
            var first = model.calls().getFirst().request();
            assertEquals(1, first.tools().size());
            var schema = first.tools().getFirst();
            assertEquals("remember", schema.name());
            var fields = (java.util.Map<?, ?>) schema.parameters().definition().get("properties");
            assertEquals(java.util.Set.of("key", "expectedVersion", "text"), fields.keySet());
            assertEquals(List.of("drink"), ((java.util.Map<?, ?>) fields.get("key")).get("enum"));
            var messages = model.calls().getLast().request().messages();
            assertEquals(List.of("TOOL_TARGET_NOT_ALLOWED", "TOOL_DENIED", "TOOL_AUTH_ERROR", "TOOL_NOT_AVAILABLE"),
                    messages.stream().filter(m -> m.role() == Message.Role.TOOL).map(Message::text).toList());
            assertFalse((events.toString() + result).contains("secret-"));
        }
    }

    @Test
    void aPendingRecordCannotPreserveARevokedWriteOrOverrideCancellation() {
        for (boolean cancel : List.of(true, false)) {
            var revoked = new AtomicBoolean();
            var writes = new AtomicInteger();
            var memory = LongTermMemory.inMemory((ctx, op, key) -> {
                if (op != RECALL) {
                    writes.incrementAndGet();
                }
                return true;
            });
            var script = ScriptedChatModel.builder().reply(calls(remember("id", "drink", 0, "secret-tea")));
            if (!cancel) {
                script.reply(ModelResponse.text("denied"));
            }
            var model = script.build();
            var states = new ArrayList<ToolEffect.Status>();
            try (var runtime = AgentRuntime.builder().contextProvider(PERSONAL)
                    .authorization(a -> cancel || !revoked.get()).toolEffectRecorder((owner, effect) -> {
                        states.add(effect.status());
                        revoked.set(true);
                    }).build()) {
                var result = runtime.run(agent(model),
                        input(memory).cancellation(() -> cancel && revoked.get()).build());
                assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.COMPLETED, result.status());
                assertEquals(List.of(ToolEffect.Status.PENDING, ToolEffect.Status.NOT_STARTED), states);
                assertEquals(0, writes.get());
                assertEquals(0, memory.recall(editor(HOME), "drink").version());
                if (!cancel) {
                    assertInstanceOf(ToolResult.Denied.class, result.steps().getFirst().toolResults().getFirst().result());
                }
                model.assertExhausted();
            }
        }
    }

    @Test
    void staleOrInvalidArgumentsNeverTriggerAnImplicitRetryOrOverwriteANewerValue() {
        var memory = LongTermMemory.inMemory((ctx, op, key) -> true);
        var model = ScriptedChatModel.of(calls(remember("save", "drink", 0, "tea"),
                        remember("stale", "drink", 0, "coffee"), remember("negative", "drink", -1, "wrong"),
                        remember("empty", "drink", 1, ""), forget(0)),
                ModelResponse.text("done"), calls(remember("change", "drink", 1, "coffee")),
                ModelResponse.text("done"), calls(forget(2)), ModelResponse.text("done"), ModelResponse.text("empty"));
        try (var app = AgentRuntime.builder().contextProvider(PERSONAL).authorization(access -> true).build()) {
            var first = app.run(agent(model), input(memory).build());
            assertEquals(RunStatus.COMPLETED, first.status());
            assertEquals(List.of(new ToolResult.Success("APPLIED"), new ToolResult.Failed("VERSION_CONFLICT"),
                    new ToolResult.Failed(), new ToolResult.Failed(), new ToolResult.Failed("VERSION_CONFLICT")),
                    first.steps().getFirst().toolResults().stream().map(ToolAction::result).toList());
            assertEquals(3, first.effects().size());
            assertEquals("tea", memory.recall(editor(HOME), "drink").content().orElseThrow().text());
            var second = app.run(agent(model), input(memory).sessionId("next").build());
            var corrected = memory.recall(editor(HOME), "drink");
            assertEquals(2, corrected.version());
            assertEquals(new VersionedText.Content("coffee", "next", second.runId()), corrected.content().orElseThrow());
            assertEquals(RunStatus.COMPLETED, app.run(agent(model), input(memory).sessionId("last").build()).status());
            var removed = memory.recall(editor(HOME), "drink");
            assertEquals(3, removed.version());
            assertTrue(removed.content().isEmpty());
            assertEquals(RunStatus.COMPLETED, app.run(agent(model), input(memory).sessionId("fresh").build()).status());
            var references = model.calls().getLast().request().messages().get(1).text();
            assertTrue(references.contains("version 3, unset"));
            assertFalse(references.contains("coffee") || references.contains("tea"));
            model.assertExhausted();
        }
    }

    @Test
    void aSuccessfulWriteSurvivesAnUncommittedSessionWithoutReplayingRemember() {
        for (boolean streaming : List.of(true, false)) {
            for (boolean conflict : List.of(true, false)) {
                var memory = LongTermMemory.inMemory((ctx, op, name) -> true);
                var attempts = new AtomicInteger();
                var store = new InMemorySessionStore();
                var events = new ArrayList<RunEvent>();
                var script = ScriptedChatModel.builder().reply(calls(remember("save", "drink", 0, "tea")));
                if (conflict) {
                    script.respond(call -> {
                        store.append(HOME, 0, List.of(Message.user("other run")));
                        return ModelResponse.text("saved");
                    });
                }
                var model = script.build();
                var request = input(memory).onEvent(events::add).modelCallBudget(conflict ? 2 : 1);
                if (streaming) {
                    request.onText(ignored -> {});
                }
                try (var app = AgentRuntime.builder().sessionStore(store).contextProvider(PERSONAL)
                        .authorization(access -> true).onToolAttempt(access -> attempts.incrementAndGet()).build()) {
                    var result = app.run(agent(model), request.build());
                    assertEquals(conflict ? RunStatus.FAILED : RunStatus.BUDGET_EXCEEDED, result.status());
                    assertEquals(conflict ? Optional.of(RunFailure.SESSION_CONFLICT) : Optional.empty(), result.failure());
                    assertEquals(1, attempts.get());
                    assertEquals(1, result.effects().size());
                    assertEquals(ToolEffect.Status.RETURNED, result.effects().getFirst().status());
                    var value = memory.recall(editor(HOME), "drink");
                    assertEquals(1, value.version());
                    assertEquals(result.runId(), value.content().orElseThrow().runId());
                    assertEquals(conflict ? List.of(Message.user("other run")) : List.of(),
                            store.load(HOME).transcript().entries());
                    assertEquals(List.of(result.status()), events.stream().filter(RunEvent.Terminal.class::isInstance)
                            .map(RunEvent.Terminal.class::cast).map(RunEvent.Terminal::status).toList());
                    model.assertExhausted();
                }
            }
        }
    }

    @Test
    void revocationDuringTheLastStorageCheckPreventsTheWriteItself() {
        for (boolean stream : List.of(true, false)) {
            var granted = new AtomicBoolean(true);
            var checks = new AtomicInteger();
            var memory = LongTermMemory.inMemory((ctx, operation, key) -> {
                if (operation == REMEMBER && checks.incrementAndGet() == 2) {
                    granted.set(false);
                }
                return true;
            });
            var model = ScriptedChatModel.of(calls(remember("save", "drink", 0, "tea")), ModelResponse.text("done"));
            var input = input(memory);
            if (stream) {
                input.onText(ignored -> {});
            }
            try (var app = AgentRuntime.builder().authorization(access -> granted.get()).contextProvider(PERSONAL).build()) {
                var result = app.run(agent(model), input.build());
                assertEquals(2, checks.get());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertInstanceOf(ToolResult.Denied.class, result.steps().getFirst().toolResults().getFirst().result());
                assertEquals(0, memory.recall(editor(HOME), "drink").version());
            }
        }
    }

    @Test
    void observingAnOperationKeyBeforeOrAfterTheHandlerNeverGrantsWriteAccess() {
        var memory = LongTermMemory.inMemory((ctx, operation, key) -> true);
        var model = ScriptedChatModel.of(calls(remember("a", "drink", 0, "tea")), ModelResponse.text("done"));
        var unauthorized = new ArrayList<VersionedText.Update>();
        var captured = new ArrayList<ToolContext>();
        try (var app = AgentRuntime.builder().authorization(access -> true).contextProvider(PERSONAL)
                .onToolAttempt(access -> {
                    captured.add(access.context());
                    unauthorized.add(memory.remember(access.context(), "drink", 0, "before"));
                }).afterToolCall((access, value) -> {
                    unauthorized.add(memory.forget(access.context(), "drink", 1));
                    return value;
                }).build()) {
            var result = app.run(agent(model), input(memory).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            unauthorized.add(memory.forget(captured.getFirst(), "drink", 1));
            assertEquals(List.of(VersionedText.Update.DENIED, VersionedText.Update.DENIED,
                    VersionedText.Update.DENIED), unauthorized);
            assertEquals("tea", memory.recall(editor(HOME), "drink").content().orElseThrow().text());
        }
    }

    @Test
    void storagePolicyReceivesTheAuthenticatedScopeWithoutTheHandlersWritePermission() {
        var permissions = new ArrayList<Boolean>();
        var observations = new ArrayList<RunContext>();
        var memory = LongTermMemory.inMemory((ctx, operation, key) -> {
            if (operation == REMEMBER) {
                observations.add(ctx);
                permissions.add(ctx instanceof ToolContext tool && tool.canUpdatePersonalData());
            }
            return true;
        });
        var model = ScriptedChatModel.of(calls(remember("a", "drink", 0, "tea")), ModelResponse.text("done"));
        try (var app = AgentRuntime.builder().authorization(access -> true).contextProvider(PERSONAL).build()) {
            var result = app.run(agent(model), input(memory).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of(false, false), permissions);
            for (var scope : observations) {
                assertEquals(result.runId(), scope.runId());
                assertEquals(HOME, scope.session());
                assertSame(ALICE, scope.identity());
                assertTrue(scope.privateContext());
                assertSame(memory, scope.require(KEY));
                assertFalse(scope.cancellation().isCancelled());
            }
            assertEquals(1, memory.recall(editor(HOME), "drink").version());
        }
    }

    @Test
    void handlerContextExpiresBeforeReturnRecordingAndCannotBeReused() {
        var captured = new ArrayList<ToolContext>();
        var authorized = new ArrayList<Boolean>();
        var late = new ArrayList<VersionedText.Update>();
        var events = new ArrayList<RunEvent>();
        var memory = LongTermMemory.inMemory((ctx, operation, key) -> true);
        record Empty() {}
        var write = Tool.define("configure", "configure", Empty.class, String.class, (ctx, value) -> {
            captured.add(ctx);
            return ctx.require(KEY).remember(ctx, "drink", 0, "tea").name();
        }).withSideEffects();
        var model = ScriptedChatModel.of(calls(new ToolCall("a", "configure", "{}")), ModelResponse.text("done"));
        var spec = AgentSpec.builder().name(HOME.agentId()).model(model).tools(write).build();
        try (var app = AgentRuntime.builder().authorization(access -> true).contextProvider(PERSONAL)
                .toolEffectRecorder((key, effect) -> {
                    if (effect.status() == ToolEffect.Status.RETURNED) {
                        var expired = captured.getFirst();
                        authorized.add(expired.canUpdatePersonalData());
                        late.add(memory.forget(expired, "drink", 1));
                    }
                }).build()) {
            var result = app.run(spec, input(memory).onEvent(events::add).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of(false), authorized);
            assertEquals(List.of(VersionedText.Update.DENIED), late);
            assertEquals(new ToolResult.Success("APPLIED"), result.steps().getFirst().toolResults().getFirst().result());
            assertFalse(events.stream().anyMatch(RunEvent.ToolDenied.class::isInstance));
            assertFalse(captured.getFirst().canUpdatePersonalData());
            assertEquals(VersionedText.Update.DENIED, memory.forget(captured.getFirst(), "drink", 1));
            assertEquals(1, memory.recall(editor(HOME), "drink").version());
        }
    }

    @Test
    void aPrivateCompactionDoesNotPromoteItsSummaryIntoAPreferenceOrSession() {
        var memory = LongTermMemory.inMemory((ctx, op, key) -> true);
        assertEquals(VersionedText.Update.APPLIED, memory.remember(editor(HOME), "drink", 0, "green tea"));
        var original = memory.recall(editor(HOME), "drink");
        var store = new InMemorySessionStore();
        var history = List.of(Message.user("old request"), Message.assistant("old answer"));
        store.append(HOME, 0, history);
        var model = ScriptedChatModel.of(ModelResponse.text("done"));
        var summary = ScriptedChatModel.of(ModelResponse.text("change the drink to coffee"));
        var budget = TokenBudget.reserveOutput(100, (active, config, request, streaming) ->
                active == model && request.messages().contains(history.getFirst()) ? 9000 : 20);
        try (var app = AgentRuntime.builder().sessionStore(store).authorization(access -> true).contextProvider(PERSONAL)
                .tokenBudget(budget).contextCompactor(ContextCompactor.incremental(summary).keepRecentTurns(0)).build()) {
            var result = app.run(agent(model), input(memory).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertTrue(result.effects().isEmpty());
            assertEquals(original, memory.recall(editor(HOME), "drink"));
            assertFalse(summary.calls().getFirst().request().messages().getLast().text().contains("green tea"));
            assertTrue(model.calls().getFirst().request().messages().stream().anyMatch(m -> m.text().contains("coffee")));
            assertEquals(List.of(history.getFirst(), history.getLast(), Message.user("secret-question"),
                    Message.assistant("done")), store.load(HOME).transcript().entries());
        }
    }

    @Test
    void aSameNamedResourceCannotStandInForTheOriginalWhenOnlyToolsAreRegistered() {
        var memory = LongTermMemory.inMemory((ctx, op, name) -> true);
        var model = ScriptedChatModel.of(calls(remember("a", "drink", 0, "tea"), forget(0)), ModelResponse.text("done"));
        var replacement = ResourceKey.of("secret-memory", LongTermMemory.class);
        try (var app = AgentRuntime.builder().authorization(access -> true).build()) {
            var result = app.run(agent(model), RunRequest.builder().identity(ALICE).sessionId("home")
                    .resource(replacement, memory).input("question").build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of(ToolDispatcher.UNAVAILABLE, ToolDispatcher.UNAVAILABLE),
                    result.steps().getFirst().toolResults().stream().map(ToolAction::result).toList());
            assertEquals(0, memory.recall(editor(HOME), "drink").version());
        }
    }
}
