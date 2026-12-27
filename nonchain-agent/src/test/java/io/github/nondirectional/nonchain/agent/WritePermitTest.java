package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.PersonalTestContext.*;
import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static org.junit.jupiter.api.Assertions.*;

class WritePermitTest {
    private static final ResourceKey<LongTermMemory> MEMORY = ResourceKey.of("memory", LongTermMemory.class);
    private static final ResourceKey<Workspace> FILES = ResourceKey.of("files", Workspace.class);
    private static final PersonalContext REFERENCES = PersonalContext.builder().memory(MEMORY, "drink").build();
    private record Empty() {}

    @Test
    void closingAHandlerAlsoFreezesDecisionsFromInFlightChecks() throws Exception {
        var unused = new ToolContext.PersonalAccess(() -> null);
        unused.close();
        assertFalse(unused.allowed());
        assertFalse(unused.requested());
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var permit = new ToolContext.PersonalAccess(() -> {
            entered.countDown();
            try {
                assertTrue(release.await(5, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                throw new AssertionError(interrupted);
            }
            return new ToolResult.Denied(TOOL_AUTH_ERROR);
        });
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var result = pool.submit(permit::allowed);
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                permit.close();
            } finally {
                release.countDown();
            }
            assertFalse(result.get(5, TimeUnit.SECONDS));
            assertFalse(permit.allowed());
            assertNull(permit.stopped());
        }
    }

    @Test
    void anUndeclaredWriteIsDeniedEvenWhenTheHandlerReturnsOrdinaryTextOrThrows() {
        for (boolean throwsAfter : List.of(false, true)) {
            var fileCalls = new AtomicInteger();
            var files = Workspace.inMemory((ctx, operation, name) -> {
                if (operation == PersonalDataPolicy.Operation.WRITE_FILE) {
                    fileCalls.incrementAndGet();
                }
                return true;
            });
            var write = Tool.define("configure", "configure", Empty.class, String.class, (ctx, input) -> {
                var outcome = ctx.require(FILES).write(ctx, "SOUL.md", 0, "private-text");
                if (throwsAfter) {
                    throw new IllegalArgumentException("secret-in-handler");
                }
                return outcome.name();
            });
            var business = Tool.define("text", "text", Empty.class, String.class, (ctx, input) -> "DENIED");
            var model = ScriptedChatModel.of(ModelResponse.tools(List.of(
                    new ToolCall("one", "configure", "{}"), new ToolCall("two", "text", "{}"))), ModelResponse.text("done"));
            var agent = AgentSpec.builder().name(HOME.agentId()).model(model).tools(write, business).build();
            var rewrites = new ArrayList<String>();
            var events = new ArrayList<RunEvent>();
            try (var app = AgentRuntime.builder().authorization(a -> true).afterToolCall((access, result) -> {
                rewrites.add(access.toolName());
                return new ToolResult.Success("business " + result.content());
            }).build()) {
                var result = app.run(agent, RunRequest.builder().identity(ALICE).sessionId("home")
                        .resource(FILES, files).input("question").onEvent(events::add).build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(0, files.read(editor(HOME), "SOUL.md").version());
                assertEquals(0, fileCalls.get());
                assertTrue(result.effects().isEmpty());
                assertEquals(List.of(new ToolAction("one", new ToolResult.Denied(TOOL_DENIED)),
                        new ToolAction("two", new ToolResult.Success("business DENIED"))),
                        result.steps().getFirst().toolResults());
                assertEquals(List.of("text"), rewrites);
                assertEquals(List.of(TOOL_DENIED), events.stream().filter(RunEvent.ToolDenied.class::isInstance)
                        .map(RunEvent.ToolDenied.class::cast).map(RunEvent.ToolDenied::code).toList());
                assertFalse((result.toString() + events).contains("secret-in-handler"));
                model.assertExhausted();
            }
        }
    }

    @Test
    void aVersionConflictRequiresTheSameLiveGrantsAsAnUpdate() {
        for (boolean file : List.of(false, true)) {
            for (boolean current : List.of(false, true)) {
                for (boolean discovery : List.of(false, true)) {
                    for (int checkpoint : List.of(1, 2)) {
                        checkVersionDecision(file, current, discovery, checkpoint);
                    }
                }
            }
        }
    }

    private static void checkVersionDecision(boolean file, boolean current, boolean discovery, int checkpoint) {
        var running = new AtomicBoolean();
        var granted = new AtomicBoolean(true);
        var checks = new AtomicInteger();
        var after = new AtomicInteger();
        var observed = new ArrayList<VersionedText.Update>();
        PersonalDataPolicy policy = (scope, operation, name) -> {
            if (running.get() && checks.incrementAndGet() == checkpoint) {
                granted.set(false);
            }
            return true;
        };
        var files = Workspace.inMemory(policy);
        var memory = LongTermMemory.inMemory(policy);
        var setup = editor(HOME);
        assertEquals(VersionedText.Update.APPLIED, files.write(setup, "SOUL.md", 0, "first"));
        assertEquals(VersionedText.Update.APPLIED, memory.remember(setup, "drink", 0, "first"));
        var tool = Tool.define("change", "change", Empty.class, String.class, (ctx, input) -> {
            long version = current ? 1 : 0;
            running.set(true);
            var update = file ? ctx.require(FILES).write(ctx, "SOUL.md", version, "second")
                    : ctx.require(MEMORY).remember(ctx, "drink", version, "second");
            observed.add(update);
            running.set(false);
            granted.set(true);
            return update.name();
        }).withSideEffects();
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("a", "change", "{}"))),
                ModelResponse.text("done"));
        var agent = AgentSpec.builder().name(HOME.agentId()).model(model).tools(tool).build();
        try (var app = AgentRuntime.builder().authorization(a -> a.discovery() != discovery || granted.get())
                .afterToolCall((access, outcome) -> {
                    after.incrementAndGet();
                    return outcome;
                }).build()) {
            var result = app.run(agent, RunRequest.builder().identity(ALICE).sessionId("home").input("question")
                    .resource(FILES, files).resource(MEMORY, memory).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of(VersionedText.Update.DENIED), observed);
            assertEquals(checkpoint, checks.get());
            var code = discovery ? TOOL_NOT_AVAILABLE : TOOL_DENIED;
            assertEquals(new ToolResult.Denied(code), result.steps().getFirst().toolResults().getFirst().result());
            assertEquals(Message.toolResult("a", code.name()), model.calls().getLast().request().messages().getLast());
            assertEquals(0, after.get());
            for (var value : List.of(files.read(editor(HOME), "SOUL.md"), memory.recall(editor(HOME), "drink"))) {
                assertEquals(1, value.version());
                assertEquals("first", value.content().orElseThrow().text());
                assertEquals(setup.runId(), value.content().orElseThrow().runId());
            }
        }
    }

    @Test
    void aSingleFailedAuthorizationAtTheStoreKeepsTheOriginalDenialThroughResultPublication() {
        var failures = new ArrayList<String>();
        for (boolean error : List.of(true, false)) {
            for (boolean remember : List.of(true, false)) {
                for (boolean stream : List.of(true, false)) {
                    try {
                        check(error, remember, stream, false);
                        check(error, remember, stream, true);
                    } catch (AssertionError failure) {
                        failures.add("error=" + error + " remember=" + remember + " stream=" + stream
                                + " " + failure.getMessage());
                    }
                }
            }
        }
        assertEquals(List.of(), failures);
    }

    private static void check(boolean error, boolean remember, boolean stream, boolean atStore) {
        var checks = new AtomicInteger();
        var denyNext = new AtomicBoolean();
        var interceptors = new AtomicInteger();
        var diagnostics = new AtomicInteger();
        var events = new ArrayList<RunEvent>();
        PersonalDataPolicy approve = (ctx, operation, key) -> {
            if ((operation == PersonalDataPolicy.Operation.REMEMBER || operation == PersonalDataPolicy.Operation.WRITE_FILE)
                    && checks.incrementAndGet() == 2) {
                if (atStore) {
                    if (error) {
                        throw new IllegalArgumentException("secret-storage");
                    }
                    return false;
                }
                denyNext.set(true);
            }
            return true;
        };
        var memory = LongTermMemory.inMemory(approve);
        var files = Workspace.inMemory(approve);
        var write = Tool.define("configure", "configure", Empty.class, String.class, (ctx, input) ->
                ctx.require(FILES).write(ctx, "SOUL.md", 0, "private-text").name()).withSideEffects();
        var call = remember ? new ToolCall("a", "remember", """
                {"key":"drink","expectedVersion":0,"text":"tea"}
                """) : new ToolCall("a", "configure", "{}");
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(call)), ModelResponse.text("done"));
        var agent = AgentSpec.builder().name(HOME.agentId()).model(model).tools(REFERENCES.rememberTool(), write).build();
        var input = RunRequest.builder().identity(ALICE).sessionId("home").input("question")
                .resource(MEMORY, memory).resource(FILES, files).onEvent(events::add);
        if (stream) {
            input.onText(ignored -> {});
        }
        try (var app = AgentRuntime.builder().authorization(access -> {
            if (!access.discovery() && denyNext.compareAndSet(true, false)) {
                if (error) {
                    throw new IllegalStateException("secret-policy");
                }
                return false;
            }
            return true;
        }).afterToolCall((access, result) -> {
            interceptors.incrementAndGet();
            return new ToolResult.Success("unexpected");
        }).diagnostics((id, ex) -> diagnostics.incrementAndGet()).build()) {
            var result = app.run(agent, input.build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(2, checks.get());
            assertFalse(denyNext.get());
            assertEquals(0, memory.recall(editor(HOME), "drink").version());
            assertEquals(0, files.read(editor(HOME), "SOUL.md").version());
            assertEquals(ToolEffect.Status.RETURNED, result.effects().getFirst().status());
            var code = error ? TOOL_AUTH_ERROR : TOOL_DENIED;
            assertEquals(new ToolResult.Denied(code), result.steps().getFirst().toolResults().getFirst().result());
            assertEquals(0, diagnostics.get());
            assertEquals(0, interceptors.get());
            assertEquals(List.of(code), events.stream().filter(RunEvent.ToolDenied.class::isInstance)
                    .map(RunEvent.ToolDenied.class::cast).map(RunEvent.ToolDenied::code).toList());
            assertEquals(Message.toolResult("a", code.name()), model.calls().getLast().request().messages().getLast());
            assertFalse((events.toString() + result).contains("secret-"));
        }
    }

    @Test
    void refusingOneOperationNeverLetsItsPolicyChangeAnotherResource() {
        var files = Workspace.inMemory((scope, operation, name) -> true);
        var checks = new AtomicInteger();
        var memory = LongTermMemory.inMemory((scope, operation, name) -> {
            if (operation == PersonalDataPolicy.Operation.REMEMBER) {
                checks.incrementAndGet();
                if (scope instanceof ToolContext tool) {
                    scope.require(FILES).write(tool, "SOUL.md", 0, "unexpected");
                }
                return false;
            }
            return true;
        });
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("a", "remember", """
                {"key":"drink","expectedVersion":0,"text":"tea"}
                """))), ModelResponse.text("done"));
        var agent = AgentSpec.builder().name(HOME.agentId()).model(model).tools(REFERENCES.rememberTool()).build();
        try (var app = AgentRuntime.builder().contextProvider(REFERENCES)
                .authorization(a -> a.toolName().equals("remember") && a.target().orElse("").equals("drink")).build()) {
            var result = app.run(agent, RunRequest.builder().identity(ALICE).sessionId("home").input("question")
                    .resource(MEMORY, memory).resource(FILES, files).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(1, checks.get());
            assertEquals(1, result.effects().size());
            assertEquals(new ToolResult.Denied(TOOL_DENIED), result.steps().getFirst().toolResults().getFirst().result());
            assertEquals(0, files.read(editor(HOME), "SOUL.md").version());
            assertEquals(0, memory.recall(editor(HOME), "drink").version());
        }
    }

    @Test
    void aHostAdapterCanRefuseTheUpdateWithoutAllowingARewrite() {
        var memory = new LongTermMemory() {
            @Override public VersionedText recall(RunContext context, String key) {
                return VersionedText.missing(context, key);
            }

            @Override public VersionedText.Update remember(ToolContext ctx, String key, long version, String text) {
                return VersionedText.Update.DENIED;
            }

            @Override public VersionedText.Update forget(ToolContext ctx, String key, long version) {
                return VersionedText.Update.DENIED;
            }
        };
        for (var later : LaterGrant.values()) {
            checkRefusal(memory, MEMORY, TOOL_DENIED, later);
            checkRefusal(memory, ResourceKey.of("memory", LongTermMemory.class), TOOL_NOT_AVAILABLE, later);
        }
    }

    private enum LaterGrant { ALLOW, DENY, ERROR }

    private static void checkRefusal(LongTermMemory memory, ResourceKey<LongTermMemory> resource,
                                     ToolResult.DenialCode code, LaterGrant later) {
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("a", "remember", """
                {"key":"drink","expectedVersion":0,"text":"tea"}
                """), new ToolCall("b", "forget", """
                {"key":"drink","expectedVersion":0}
                """))), ModelResponse.text("done"));
        var agent = AgentSpec.builder().name(HOME.agentId()).model(model)
                .tools(REFERENCES.rememberTool(), REFERENCES.forgetTool()).build();
        var rewrites = new AtomicInteger();
        var returned = new ArrayList<String>();
        var events = new ArrayList<RunEvent>();
        try (var app = AgentRuntime.builder().toolEffectRecorder((key, effect) -> {
            if (effect.status() == ToolEffect.Status.RETURNED) {
                returned.add(effect.toolName());
            }
        }).authorization(a -> {
            if (!a.discovery() && returned.contains(a.toolName())) {
                return switch (later) {
                    case ALLOW -> true;
                    case DENY -> false;
                    case ERROR -> throw new IllegalStateException("secret-later-grant");
                };
            }
            return true;
        }).afterToolCall((access, result) -> {
            rewrites.incrementAndGet();
            return new ToolResult.Success("unexpected");
        }).build()) {
            var result = app.run(agent, RunRequest.builder().identity(ALICE).sessionId("home")
                    .input("question").resource(resource, memory).onEvent(events::add).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of("remember", "forget"), returned);
            assertEquals(List.of(new ToolResult.Denied(code), new ToolResult.Denied(code)),
                    result.steps().getFirst().toolResults().stream().map(ToolAction::result).toList());
            assertEquals(List.of(code, code), events.stream().filter(RunEvent.ToolDenied.class::isInstance)
                    .map(RunEvent.ToolDenied.class::cast).map(RunEvent.ToolDenied::code).toList());
            assertEquals(List.of(Message.toolResult("a", code.name()), Message.toolResult("b", code.name())),
                    model.calls().getLast().request().messages().stream()
                            .filter(m -> m.role() == Message.Role.TOOL).toList());
            assertEquals(0, rewrites.get());
        }
    }

    @Test
    void aRecordingFailureOrRealCancellationTakesPriorityOverADeniedWrite() {
        for (boolean cancel : List.of(true, false)) {
            var cancelled = new AtomicBoolean();
            var files = Workspace.inMemory((ctx, operation, key) -> operation != PersonalDataPolicy.Operation.WRITE_FILE);
            var write = Tool.define("configure", "configure", Empty.class, String.class, (ctx, input) ->
                    ctx.require(FILES).write(ctx, "SOUL.md", 0, "private-text").name()).withSideEffects();
            var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("a", "configure", "{}"))));
            var agent = AgentSpec.builder().name(HOME.agentId()).model(model).tools(write).build();
            var events = new ArrayList<RunEvent>();
            var rewrites = new AtomicInteger();
            try (var app = AgentRuntime.builder().authorization(a -> true).afterToolCall((access, result) -> {
                rewrites.incrementAndGet();
                return new ToolResult.Success("unexpected");
            }).toolEffectRecorder((key, effect) -> {
                if (effect.status() == ToolEffect.Status.RETURNED) {
                    if (cancel) {
                        cancelled.set(true);
                    } else {
                        throw new IllegalArgumentException("secret-recorder");
                    }
                }
            }).build()) {
                var result = app.run(agent, RunRequest.builder().identity(ALICE).sessionId("home")
                        .input("question").resource(FILES, files).cancellation(cancelled::get).onEvent(events::add).build());
                assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.FAILED, result.status());
                if (!cancel) {
                    assertEquals(RunFailure.EFFECT_RECORD_ERROR, result.failure().orElseThrow());
                }
                assertEquals(0, files.read(editor(HOME), "SOUL.md").version());
                assertEquals(ToolEffect.Status.RETURNED, result.effects().getFirst().status());
                assertEquals(cancel ? new ToolResult.Cancelled() : new ToolResult.Failed(),
                        result.steps().getFirst().toolResults().getFirst().result());
                var expected = cancel ? RunEvent.ToolOutcome.CANCELLED : RunEvent.ToolOutcome.FAILED;
                assertEquals(List.of(expected), events.stream().filter(RunEvent.ToolFinished.class::isInstance)
                        .map(RunEvent.ToolFinished.class::cast).map(RunEvent.ToolFinished::outcome).toList());
                assertFalse(events.stream().anyMatch(RunEvent.ToolDenied.class::isInstance));
                assertEquals(0, rewrites.get());
                model.assertExhausted();
            }
        }
    }
}
