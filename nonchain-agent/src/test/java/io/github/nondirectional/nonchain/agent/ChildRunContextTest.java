package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ChildRunContextTest {
    private static final SessionKey CHILD = new SessionKey(OWNER, "writer", "home");
    private static final SessionKey PARENT = new SessionKey(OWNER, "office", "home");

    @Test
    void onlyExplicitReferencesFollowThisRunWhileTheIndependentSessionResumes() {
        for (boolean inherit : List.of(false, true)) {
            var sessions = new InMemorySessionStore();
            var loads = new AtomicInteger();
            var selections = new ArrayList<List<Message>>();
            var model = ScriptedChatModel.of(foreground(), foreground(), ModelResponse.text("first"),
                    foreground(), ModelResponse.text("second"));
            var kid = ScriptedChatModel.of(ModelResponse.text("response 1"), ModelResponse.text("response 2"),
                    ModelResponse.text("response 3"));
            var target = Delegation.to(child(kid).build()).resumeWith(sessions).selectHistory(messages -> {
                selections.add(messages);
                return messages;
            });
            if (inherit) {
                target.inheritContext();
            }
            var spec = parent(model).instructions("parent instructions").delegations(target.build()).build();
            try (var app = AgentRuntime.builder().authorization(a -> true).contextProvider(scope ->
                    ContextSnapshot.of("parent platform", List.of("ref " + loads.incrementAndGet())))
                    .tokenBudget(TokenBudget.reserveOutput(10, (m, c, input, stream) -> 20))
                    .sessionStore(sessions).build()) {
                assertEquals("first", app.run(spec, request().build()).output());
                assertEquals("second", app.run(spec, request().input("second question").build()).output());
            }
            assertEquals(2, loads.get());
            assertEquals(List.of(List.of(Message.user("parent input"))), selections);
            assertEquals(3, kid.callCount());
            for (var call : kid.calls()) {
                var input = call.request();
                var texts = input.messages().stream().map(Message::text).toList();
                assertTrue(input.privateContext());
                assertEquals(10, input.maxOutputTokens());
                assertEquals(inherit && call.number() < 3, texts.stream().anyMatch(t -> t.contains("ref 1")));
                assertEquals(inherit && call.number() == 3, texts.stream().anyMatch(t -> t.contains("ref 2")));
                assertFalse(texts.stream().anyMatch(t -> t.contains("parent platform") || t.contains("parent instructions")));
                assertEquals(call.number() == 1, texts.contains("parent input"));
                assertEquals(call.number() > 1, texts.contains("response 1"));
                assertFalse(texts.contains("second question"));
                assertEquals(Message.user("draft"), input.messages().getLast());
            }
            assertTrue(model.calls().stream().allMatch(c -> c.request().messages().stream()
                    .anyMatch(m -> m.text().contains(c.number() <= 3 ? "ref 1" : "ref 2"))));
            assertEquals(new Session(CHILD, 3, new Transcript(List.of(Message.user("draft"),
                    Message.assistant("response 1"), Message.user("draft"), Message.assistant("response 2"),
                    Message.user("draft"), Message.assistant("response 3")))), sessions.load(CHILD));
            assertEquals(2, sessions.load(PARENT).version());
            assertEquals(0, sessions.load(new SessionKey(new RunIdentity("tenant", "other"), "writer", "home")).version());
            model.assertExhausted();
            kid.assertExhausted();
        }
    }

    @Test
    void parentInteractionsRequireAnExplicitHistorySelectorOnBothPaths() {
        for (boolean background : List.of(false, true)) {
            var sessions = new InMemorySessionStore();
            sessions.append(PARENT, 0, List.of(Message.user("earlier question"), Message.assistant("old reply")));
            var model = ScriptedChatModel.of(delegate(background), ModelResponse.text("wait"), ModelResponse.text("done"));
            var kid = ScriptedChatModel.of(ModelResponse.text("drafted"));
            var spec = parent(model).instructions("parent system").delegates(child(kid).build()).build();
            try (var runtime = AgentRuntime.builder().sessionStore(sessions).authorization(a -> true).build()) {
                var result = runtime.run(spec, request().build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(background, result.children().getFirst().link().background());
                assertEquals(List.of(Message.system("private instruction for writer"), Message.user("draft")),
                        kid.calls().getFirst().request().messages());
            }
            kid.assertExhausted();
        }
    }

    @Test
    void selectorCanOnlyRetainOriginalInteractionsAndWholeOrderedToolGroups() {
        for (int mode = 0; mode < 5; mode++) {
            int selection = mode;
            var sessions = new InMemorySessionStore();
            var group = List.of(Message.assistant("", List.of(new ToolCall("x", "first", "{}"),
                            new ToolCall("y", "second", "{}"))),
                    Message.toolResult("x", "first result"), Message.toolResult("y", "second result"));
            var entries = new ArrayList<Message>();
            entries.add(Message.user("old"));
            entries.addAll(group);
            entries.add(Message.assistant("history"));
            sessions.append(PARENT, 0, entries);
            var exposed = new AtomicReference<List<Message>>();
            var kid = ScriptedChatModel.of(ModelResponse.text("drafted"));
            var model = ScriptedChatModel.of(delegate(mode == 4), ModelResponse.text("wait"), ModelResponse.text("done"));
            var selected = Delegation.to(child(kid).build()).selectHistory(source -> {
                exposed.set(source);
                var kept = new ArrayList<Message>();
                kept.add(Message.system("fake system"));
                kept.add(Message.user("invented"));
                switch (selection) {
                    case 0 -> kept.addAll(source.subList(1, 4));
                    case 1 -> kept.addAll(source.subList(1, 3));
                    case 2 -> kept.addAll(List.of(source.get(1), source.get(3), source.get(2)));
                    case 3 -> kept.addAll(List.of(source.get(1), source.get(2), Message.toolResult("y", "second result")));
                    case 4 -> kept.addAll(source.subList(2, 4));
                    default -> throw new AssertionError();
                }
                kept.add(source.getLast());
                return kept;
            }).build();
            var notices = new ArrayList<RunNotice>();
            try (var runtime = AgentRuntime.builder().sessionStore(sessions).authorization(a -> true).build()) {
                var input = request().notice("ui", "invisible").onNotice(notices::add).build();
                var spec = parent(model).instructions("parent system").delegations(selected).build();
                assertEquals(RunStatus.COMPLETED, runtime.run(spec, input).status());
            }
            assertEquals(1, notices.size());
            entries.add(Message.user("parent input"));
            assertEquals(entries, exposed.get());
            assertThrows(UnsupportedOperationException.class, () -> exposed.get().clear());
            var expected = new ArrayList<Message>();
            expected.add(Message.system("private instruction for writer"));
            if (mode == 0) {
                expected.addAll(group);
            }
            expected.add(Message.user("parent input"));
            expected.add(Message.user("draft"));
            assertEquals(expected, kid.calls().getFirst().request().messages());
            kid.assertExhausted();
        }
    }

    private enum Revoke { BEFORE_SELECTION, DURING_SELECTION, ESTIMATION, SUMMARY, DISPATCH, NEVER }

    @Test
    void selectedForegroundReceiptsStayBoundToTheirOriginalDelegation() {
        for (var timing : Revoke.values()) {
            var revoked = new AtomicBoolean();
            var selections = new AtomicInteger();
            var estimates = new AtomicInteger();
            var first = ScriptedChatModel.of(ModelResponse.text("original receipt"));
            var second = ScriptedChatModel.of(ModelResponse.text("checked"));
            var summary = ScriptedChatModel.of();
            var store = new InMemorySessionStore();
            store.append(PARENT, 0, List.of(Message.user("previous"), Message.assistant("old")));
            var planner = ScriptedChatModel.builder().reply(foreground()).respond(request -> {
                revoked.set(timing == Revoke.BEFORE_SELECTION);
                // A later group may reuse the exact same model call ID.
                return ModelResponse.tools(List.of(task("delegate", "critic", "verify", false)));
            }).reply(ModelResponse.text("done")).build();
            var critic = Delegation.to(target("critic", second).build()).selectHistory(history -> {
                selections.incrementAndGet();
                if (timing == Revoke.DURING_SELECTION) {
                    revoked.set(true);
                }
                return history;
            }).build();
            var spec = parent(planner).delegations(Delegation.to(child(first).build()).build(), critic).build();
            var input = request().onChildProgress(progress -> {
                if (timing == Revoke.DISPATCH && progress.link().step() == 2
                        && progress.event().orElse(null) instanceof RunEvent.ModelStarted) {
                    revoked.set(true);
                }
            }).build();
            try (var app = AgentRuntime.builder().authorization(a -> !revoked.get()
                    || a.childRunId().isEmpty() || !"writer".equals(a.target().orElse(null)))
                    .sessionStore(store).contextCompactor(ContextCompactor.incremental(summary).keepRecentTurns(0))
                    .tokenBudget(TokenBudget.reserveOutput(10, (model, config, request, stream) -> {
                        if (model == summary) {
                            revoked.set(true);
                        }
                        if (model == second) {
                            estimates.incrementAndGet();
                            if (timing == Revoke.SUMMARY) {
                                return 8200;
                            }
                            if (timing == Revoke.ESTIMATION) {
                                revoked.set(true);
                            }
                        }
                        return 10;
                    })).build()) {
                var result = app.run(spec, input);
                first.assertExhausted();
                assertEquals(timing != Revoke.NEVER, revoked.get(), timing.name());
                assertEquals(0, summary.callCount());
                assertEquals(timing == Revoke.NEVER ? 1 : 0, second.callCount(), timing.name());
                assertEquals(timing == Revoke.BEFORE_SELECTION ? 0 : 1, selections.get());
                assertEquals(switch (timing) {
                    case BEFORE_SELECTION, DURING_SELECTION -> 0;
                    default -> 1;
                }, estimates.get());
                if (timing == Revoke.NEVER) {
                    assertEquals(RunStatus.COMPLETED, result.status());
                    assertTrue(second.calls().getFirst().request().messages()
                            .contains(Message.toolResult("delegate", "original receipt")));
                } else {
                    assertEquals(RunFailure.DELEGATION_DENIED, result.failure().orElseThrow());
                    assertEquals(2, planner.callCount());
                }
            }
        }
    }

    @Test
    void parentAndChildPoliciesBothConstrainToolsWithoutChangingHostBindings() {
        var key = ResourceKey.of("service", StringBuilder.class);
        var handle = new StringBuilder("owned");
        var invoked = new ArrayList<ToolContext>();
        var escaped = new AtomicInteger();
        var tool = Tool.define("read", "read", Empty.class, String.class, (ctx, args) -> {
            invoked.add(ctx);
            return ctx.require(key) + " " + ctx.identity().userId();
        });
        var tools = new ArrayList<Tool<?, ?>>();
        tools.add(tool);
        for (var name : List.of("parent_hidden", "child_hidden")) {
            tools.add(Tool.define(name, "hidden", Empty.class, String.class, (ctx, args) -> {
                escaped.incrementAndGet();
                return "wrong";
            }));
        }
        var spoof = "{\"userId\":\"forged\",\"agentId\":\"office\",\"tenantId\":\"bad\",\"sessionId\":\"away\"}";
        var kid = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("1", "child_hidden", "{}"),
                new ToolCall("2", "parent_hidden", "{}"), new ToolCall("3", "read", spoof))), ModelResponse.text("ok"));
        var model = ScriptedChatModel.of(foreground(), ModelResponse.text("final"));
        var target = Delegation.to(child(kid).tools(tools.toArray(Tool[]::new)).build())
                .authorization(a -> !"child_hidden".equals(a.toolName())).build();
        try (var runtime = AgentRuntime.builder().authorization(a -> !"parent_hidden".equals(a.toolName())).build()) {
            var input = request().resource(key, handle).build();
            var result = runtime.run(parent(model).delegations(target).build(), input);
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(0, escaped.get());
            assertEquals(1, invoked.size());
            var scope = invoked.getFirst();
            assertSame(OWNER, scope.identity());
            assertSame(handle, scope.get(key).orElse(null));
            assertTrue(scope.get(ResourceKey.of("service", StringBuilder.class)).isEmpty());
            assertEquals(CHILD, scope.session());
            var link = result.children().getFirst().link();
            assertEquals(link, scope.origin().orElse(null));
            assertEquals(link.runId(), scope.runId());
            assertEquals(result.runId(), link.parentRunId());
            assertNotEquals(result.runId(), scope.runId());
            assertTrue(kid.calls().stream().allMatch(c -> c.request().tools().equals(List.of(tool.schema()))));
            assertEquals(List.of(Message.toolResult("1", "TOOL_NOT_AVAILABLE"),
                    Message.toolResult("2", "TOOL_NOT_AVAILABLE"), Message.toolResult("3", "owned operator")),
                    kid.calls().getLast().request().messages().subList(3, 6));
        }
        kid.assertExhausted();
    }

    @Test
    @org.junit.jupiter.api.Timeout(15)
    void concurrentParentsShareDefinitionsWithoutSharingHistoryOrReferences() {
        var config = new ModelConfig("shared", ModelCapabilities.of(4096, 50, ModelCapabilities.Feature.values()));
        var waiting = new CyclicBarrier(2);
        var sessions = new InMemorySessionStore();
        var service = ResourceKey.of("service", String.class);
        var read = Tool.define("read", "read", Empty.class, String.class, (ctx, args) -> {
            waiting.await(5, TimeUnit.SECONDS);
            return ctx.identity().userId() + " " + ctx.require(service);
        });
        var shared = new AbstractChatModel(config) {
            @Override protected ModelResponse doGenerate(ModelRequest req) {
                var messages = req.messages();
                var last = messages.getLast();
                if (messages.stream().anyMatch(m -> m.text().contains("private instruction for writer"))) {
                    if (last.role() != Message.Role.TOOL) {
                        return call("r", "read");
                    }
                    var reference = messages.stream().filter(m -> m.text().startsWith("[Host reference data]"))
                            .findFirst().orElseThrow().text();
                    return ModelResponse.text(last.text() + " " + reference);
                }
                if (last.text().equals("parent input")) {
                    return delegate(true);
                }
                return ModelResponse.text(last.text().startsWith("[Delegated result]") ? last.text() : "provisional");
            }
        };
        var spec = parent(shared).delegations(Delegation.to(child(shared).tools(read).build())
                .resumeWith(sessions).inheritContext().build()).build();
        var alice = new RunIdentity("team", "Alice");
        var bob = new RunIdentity("team", "Bob");
        try (var app = AgentRuntime.builder().authorization(a -> true).sessionStore(sessions)
                .contextProvider(ctx -> ContextSnapshot.of("", List.of(ctx.identity().userId() + "-preference"))).build()) {
            var left = app.start(spec, request().identity(alice).resource(service, "resource-A").build(), e -> {});
            var right = app.start(spec, request().identity(bob).resource(service, "resource-B").build(), e -> {});
            for (var identity : List.of(alice, bob)) {
                var result = (identity == alice ? left : right).await();
                assertEquals(RunStatus.COMPLETED, result.status());
                assertTrue(result.output().contains(identity.userId() + "-preference"));
                assertTrue(result.output().contains(identity == alice ? "Alice resource-A" : "Bob resource-B"));
                assertFalse(result.output().contains(identity == alice ? "Bob" : "Alice"));
                assertEquals(1, result.children().size());
                var childSession = sessions.load(new SessionKey(identity, "writer", "home"));
                assertEquals(1, childSession.version());
                assertTrue(childSession.transcript().entries().getLast().text().contains(identity.userId()));
                assertEquals(1, sessions.load(new SessionKey(identity, "office", "home")).version());
            }
            assertNotEquals(left.await().children().getFirst().link().runId(), right.await().children().getFirst().link().runId());
        }
    }

    @Test
    void selectorFailureAndForeignSessionNeverStartTheChildModel() {
        for (boolean foreign : List.of(true, false)) {
            var kid = ScriptedChatModel.of();
            var model = ScriptedChatModel.of(foreground(), ModelResponse.text("retry manually"));
            var selections = new AtomicInteger();
            var target = Delegation.to(child(kid).build()).selectHistory(messages -> {
                selections.incrementAndGet();
                throw new IllegalStateException("private");
            });
            if (foreign) {
                target.resumeWith(new SessionStore() {
                    @Override public Session load(SessionKey key) {
                        return Session.empty(PARENT);
                    }
                    @Override public long append(SessionKey key, long version, List<Message> entries) {
                        throw new AssertionError();
                    }
                });
            }
            try (var runtime = AgentRuntime.builder().authorization(a -> true).build()) {
                var result = runtime.run(parent(model).delegations(target.build()).build(), request().build());
                assertEquals(RunStatus.FAILED, result.children().getFirst().status());
                assertEquals(Message.toolResult("delegate", "FAILED"), model.calls().getLast().request().messages().getLast());
            }
            assertEquals(foreign ? 0 : 1, selections.get());
            kid.assertExhausted();
        }
    }
}
