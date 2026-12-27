package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.PersonalDataPolicy.Operation.*;
import static io.github.nondirectional.nonchain.agent.PersonalTestContext.*;
import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static org.junit.jupiter.api.Assertions.*;

class PersonalReadAccessTest {
    private static final ResourceKey<Workspace> FILES = ResourceKey.of("workspace", Workspace.class);
    private static final ResourceKey<LongTermMemory> MEMORY = ResourceKey.of("memory", LongTermMemory.class);
    private record Empty() {}

    @Test
    void revocationWhileWaitingForStorageNeverReachesTheHandlerOrTheConversation() throws Exception {
        for (boolean view : List.of(false, true)) {
            for (boolean after : List.of(false, true)) {
                for (var operation : List.of(READ_FILE, RECALL, LIST_FILE)) {
                    check(operation, view, after, false);
                    check(operation, view, after, true);
                }
            }
        }
    }

    private static void check(PersonalDataPolicy.Operation expected, boolean view, boolean after,
                              boolean error) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var granted = new AtomicBoolean(true);
        var reached = new AtomicInteger();
        var transformations = new AtomicInteger();
        var events = new ArrayList<RunEvent>();
        PersonalDataPolicy policy = (scope, operation, name) -> {
            if (operation == expected) {
                entered.countDown();
                try {
                    return release.await(5, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    throw new AssertionError(interrupted);
                }
            }
            return true;
        };
        var files = Workspace.inMemory(policy);
        var memory = LongTermMemory.inMemory(policy);
        assertEquals(VersionedText.Update.APPLIED, files.write(editor(HOME), "secret-file", 0, "secret-text"));
        assertEquals(VersionedText.Update.APPLIED, memory.remember(editor(HOME), "drink", 0, "secret-value"));
        var read = Tool.define("read", "read", Empty.class, String.class, (ctx, input) -> {
            RunContext scope = view ? ctx.withoutToolAccess() : ctx;
            var text = switch (expected) {
                case READ_FILE -> scope.require(FILES).read(scope, "secret-file").content().orElseThrow().text();
                case RECALL -> scope.require(MEMORY).recall(scope, "drink").content().orElseThrow().text();
                case LIST_FILE -> String.join(",", scope.require(FILES).list(scope));
                default -> throw new AssertionError();
            };
            reached.incrementAndGet();
            return text;
        });
        var model = script();
        var store = new InMemorySessionStore();
        var builder = AgentRuntime.builder().sessionStore(store).authorization(access -> {
            if (access.discovery() || granted.get()) {
                return true;
            }
            if (error) {
                throw new IllegalArgumentException("secret-policy");
            }
            return false;
        });
        if (after) {
            builder.afterToolCall((access, value) -> {
                transformations.incrementAndGet();
                return value;
            });
        }
        try (var app = builder.build()) {
            var agent = AgentSpec.builder().name(HOME.agentId()).model(model).tools(read).build();
            var handle = app.start(agent, RunRequest.builder().identity(ALICE).sessionId("home").input("question")
                    .resource(FILES, files).resource(MEMORY, memory).build(), events::add);
            try {
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                granted.set(false);
            } finally {
                release.countDown();
            }
            var result = handle.await();
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(0, reached.get(), expected.name());
            assertEquals(0, transformations.get());
            var code = error ? TOOL_AUTH_ERROR : TOOL_DENIED;
            assertEquals(new ToolResult.Denied(code), result.steps().getFirst().toolResults().getFirst().result());
            assertEquals(List.of(code), events.stream().filter(RunEvent.ToolDenied.class::isInstance)
                    .map(RunEvent.ToolDenied.class::cast).map(RunEvent.ToolDenied::code).toList());
            var next = model.calls().getLast().request().messages();
            assertEquals(Message.toolResult("request", code.name()), next.getLast());
            assertTrue(next.stream().noneMatch(m -> m.text().contains("secret-")));
            assertTrue(store.load(HOME).transcript().entries().stream().noneMatch(m -> m.text().contains("secret-")));
            model.assertExhausted();
        }
    }

    @Test
    void recheckAfterTheHandlerWithNoInterceptorsAndCloseItsReadPermission() {
        var access = new AtomicBoolean(true);
        var seen = new AtomicReference<RunContext>();
        var files = Workspace.inMemory((scope, operation, name) -> true);
        assertEquals(VersionedText.Update.APPLIED, files.write(editor(HOME), "private", 0, "secret-text"));
        var read = Tool.define("read", "read", Empty.class, String.class, (ctx, input) -> {
            seen.set(ctx.withoutToolAccess());
            var file = ctx.require(FILES).read(seen.get(), "private");
            access.set(false);
            return file.content().orElseThrow().text();
        });
        var model = script();
        try (var app = AgentRuntime.builder().authorization(a -> a.discovery() || access.get()).build()) {
            var agent = AgentSpec.builder().name(HOME.agentId()).model(model).tools(read).build();
            var result = app.run(agent, RunRequest.builder().identity(ALICE).sessionId("home").input("question")
                    .resource(FILES, files).build());
            assertFalse(access.get());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(new ToolResult.Denied(TOOL_DENIED), result.steps().getFirst().toolResults().getFirst().result());
            access.set(true);
            assertThrows(SecurityException.class, () -> files.read(seen.get(), "private"));
            assertThrows(SecurityException.class, () -> files.list(seen.get()));
            model.assertExhausted();
        }
    }

    @Test
    void discoveryAndExecutionMustStillAllowFormattingAndPublication() {
        record Receipt(List<String> values) {}
        for (boolean discovery : List.of(false, true)) {
            for (boolean beforeFormatting : List.of(false, true)) {
                var access = new AtomicBoolean(true);
                var reads = new AtomicInteger();
                var memory = LongTermMemory.inMemory((ctx, operation, name) -> true);
                assertEquals(VersionedText.Update.APPLIED, memory.remember(editor(HOME), "drink", 0, "secret-value"));
                var read = Tool.define("read", "read", Empty.class, Receipt.class, (ctx, input) -> {
                    var value = ctx.require(MEMORY).recall(ctx, "drink").content().orElseThrow().text();
                    if (beforeFormatting) {
                        access.set(false);
                    }
                    return new Receipt(new java.util.AbstractList<>() {
                        @Override public String get(int i) {
                            reads.incrementAndGet();
                            access.set(false);
                            return value;
                        }

                        @Override public int size() {
                            return 1;
                        }
                    });
                });
                var model = script();
                try (var app = AgentRuntime.builder().authorization(a ->
                        a.discovery() != discovery || access.get()).build()) {
                    var agent = AgentSpec.builder().name(HOME.agentId()).model(model).tools(read).build();
                    var result = app.run(agent, RunRequest.builder().identity(ALICE).sessionId("home").input("question")
                            .resource(MEMORY, memory).build());
                    assertFalse(access.get());
                    assertEquals(RunStatus.COMPLETED, result.status());
                    assertEquals(beforeFormatting, reads.get() == 0);
                    var code = discovery ? TOOL_NOT_AVAILABLE : TOOL_DENIED;
                    assertEquals(new ToolResult.Denied(code), result.steps().getFirst().toolResults().getFirst().result());
                    assertEquals(Message.toolResult("request", code.name()),
                            model.calls().getLast().request().messages().getLast());
                    model.assertExhausted();
                }
            }
        }
    }

    private static ScriptedChatModel script() {
        return ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("request", "read", "{}"))),
                ModelResponse.text("done"));
    }
}
