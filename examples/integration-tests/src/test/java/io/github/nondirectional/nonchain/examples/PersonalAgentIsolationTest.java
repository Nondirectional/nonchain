package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.*;
import java.util.concurrent.*;

import static io.github.nondirectional.nonchain.agent.DelegationCatalog.DELEGATE;
import static io.github.nondirectional.nonchain.examples.PersonalHost.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class PersonalAgentIsolationTest {
    private static final ResourceKey<User> OWNER = ResourceKey.of("host-resource", User.class);
    private static final String SESSION = "shared-session";

    @Test
    void sharesAnAgentAcrossPrivateUsersAndLegacyWithParallelToolsAndQueuedDelegation() throws Exception {
        for (var mode : MODES) {
            for (var first : List.of("blank", "profiled")) {
                delegated(mode, first, true);
            }
        }
    }

    @Test
    void abSameSessionNameConcurrentIsolationAndTracePropagation() throws Exception {
        delegated(new Mode(false, true), "profiled", false);
        delegated(new Mode(true, true), "blank", false);
    }

    @Test
    void abTrulyConcurrentRunsWithBarrierDoNotCrossHandles() throws Exception {
        for (var mode : MODES) {
            var host = new PersonalHost(mode);
            var users = List.of(new User(host, "alice"), new User(host, "bob"));
            var barrier = new CyclicBarrier(4);
            var tool = Tool.define("read", "read the caller's resource", Slot.class, String.class,
                    (context, slot) -> read(context, slot, barrier));
            var model = host.model(request -> {
                var user = caller(users, request);
                if (request.messages().getLast().role() == Message.Role.USER) {
                    return calls(readCall(1), readCall(2));
                }
                return answer(user.mark("answer"));
            });
            var spec = AgentSpec.builder().name("personal").model(model).tools(tool).build();
            try (var runtime = host.runtime().authorization(access -> access.toolName().equals("read"))
                    .maxParallelTools(2).build()) {
                runTogether(runtime, spec, users);
            }
            for (var user : users) {
                user.verifyParent(users, 2, 2);
                assertTrue(user.result.children().isEmpty());
                assertTrue(user.output.progress.isEmpty());
                assertEquals(2, user.reads.size());
            }
        }
    }

    record Slot(int number) {}
    record Read(SessionKey key, RunId id, int slot, Optional<ChildLink> origin,
                Optional<TraceContext> trace, User before, User after) {}

    private static String read(ToolContext context, Slot slot, CyclicBarrier barrier) {
        var user = context.require(OWNER);
        var trace = TraceContext.current();
        if (barrier != null) meet(barrier);
        var after = context.require(OWNER);
        user.reads.add(new Read(context.session(), context.runId(), slot.number(), context.origin(), trace, user, after));
        return after.mark("value-" + slot.number());
    }

    private static ToolCall readCall(int slot) {
        return new ToolCall("read-" + slot, "read", "{\"number\":" + slot + "}");
    }

    private static User caller(List<User> users, ModelRequest request) {
        var matches = users.stream().filter(user -> request.messages().contains(Message.user(user.mark("input"))))
                .toList();
        assertEquals(1, matches.size());
        var user = matches.getFirst();
        user.inputs.add(request);
        return user;
    }

    private static void runTogether(AgentRuntime runtime, AgentSpec spec, List<User> users) throws Exception {
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = new ArrayList<Future<RunResult>>();
            for (var user : users) {
                var input = user.output.request(user.key, user.mark("input"));
                if (user.personal()) input.resource(OWNER, user);
                var request = input.build();
                jobs.add(pool.submit(() -> {
                    var result = runtime.run(spec, request);
                    assertTrue(TraceContext.current().isEmpty());
                    return result;
                }));
            }
            var ids = new HashSet<RunId>();
            for (int i = 0; i < jobs.size(); i++) {
                var result = jobs.get(i).get(25, TimeUnit.SECONDS);
                users.get(i).result = result;
                assertTrue(ids.add(result.runId()));
                for (var child : result.children()) assertTrue(ids.add(child.link().runId()));
            }
        }
    }

    private static final class User {
        final PersonalHost host;
        final SessionKey key;
        final PersonalHost.Channels output;
        final List<Read> reads = new CopyOnWriteArrayList<>();
        final List<ModelRequest> inputs = new CopyOnWriteArrayList<>();
        final List<String> starts = new CopyOnWriteArrayList<>();
        final Map<String, List<ModelRequest>> childInputs = new ConcurrentHashMap<>();
        final CompletableFuture<Void> occupied = new CompletableFuture<>();
        final CompletableFuture<Void> release = new CompletableFuture<>();
        RunResult result;

        boolean personal() {
            return !key.identity().userId().equals("third");
        }

        User(PersonalHost host, String name) {
            this.host = host;
            key = new SessionKey(host.identity(name), "personal", SESSION);
            output = host.channels();
            host.stores.sessions().append(key, 0, List.of(Message.user(mark("history"))));
        }

        String mark(String kind) {
            return "secret-" + key.identity().userId() + "-" + kind;
        }

        void onlyMine(List<User> users, String content) {
            for (var user : users) {
                if (user != this) assertFalse(content.contains(user.mark("")));
            }
        }

        void verifyParent(List<User> users, int steps, int totalCalls) {
            output.verify(key, result, RunStatus.COMPLETED, units(totalCalls));
            assertEquals(mark("answer"), result.output());
            assertEquals(steps, result.steps().size());
            var replies = steps == 3 ? List.of(mark("waiting"), mark("answer")) : List.of(mark("answer"));
            var visible = host.mode.stream() ? replies : List.<String>of();
            assertEquals(visible, output.text);
            assertEquals(visible.stream().map(value -> "secret-thinking-" + value).toList(), output.thinking);
            assertEquals(steps, inputs.size());
            for (var request : inputs) {
                assertTrue(request.privateContext());
                assertTrue(request.messages().contains(Message.user(mark("history"))));
                onlyMine(users, body(request.messages()));
            }
            var db = host.reopen();
            var saved = db.sessions().load(key);
            assertEquals(2, saved.version());
            var entries = saved.transcript().entries();
            assertEquals(switch (steps) {
                case 1 -> 3;
                case 2 -> 6;
                case 3 -> 9;
                default -> throw new AssertionError(steps);
            }, entries.size());
            assertEquals(Message.user(mark("history")), entries.getFirst());
            assertEquals(Message.user(mark("input")), entries.get(1));
            assertEquals(Message.assistant(mark("answer")), entries.getLast());
            onlyMine(users, body(entries));
            for (var user : users) {
                if (user != this) assertTrue(db.traces().find(user.key, result.runId()).isEmpty());
            }
            assertFalse(body(entries).contains("secret-thinking-"));
            assertFalse(body(entries).contains(mark("profile")));
            if (!personal()) return;
            for (int slot = 1; slot <= 2; slot++) {
                var receipt = Message.toolResult("read-" + slot, mark("value-" + slot));
                assertTrue(inputs.get(1).messages().contains(receipt));
                assertTrue(entries.contains(receipt));
                verifyRead(key, result.runId(), slot);
            }
        }

        void verifyRead(SessionKey session, RunId id, int slot) {
            var matches = reads.stream().filter(read -> read.id().equals(id) && read.slot() == slot).toList();
            assertEquals(1, matches.size());
            var read = matches.getFirst();
            assertSame(this, read.before());
            assertSame(this, read.after());
            assertEquals(session, read.key());
            assertEquals(result.children().stream().map(ChildRun::link).filter(link -> link.runId().equals(id))
                    .findFirst(), read.origin());
            assertEquals(host.mode.trace(), read.trace().isPresent());
            read.trace().ifPresent(context -> {
                assertEquals(id, context.runId());
                var trace = host.reopen().traces().find(session, id).orElseThrow();
                assertEquals(toolSpan(trace, slot).id(), context.spanId());
            });
        }
    }

    private static void delegated(Mode mode, String first, boolean third) throws Exception {
        var host = new PersonalHost(mode);
        var users = new ArrayList<>(List.of(new User(host, "alice"), new User(host, "bob")));
        if (third) users.add(new User(host, "third"));
        var together = new CyclicBarrier(users.size());
        var parallel = new CyclicBarrier(4);
        var loaded = new CopyOnWriteArrayList<User>();
        String second = first.equals("profiled") ? "blank" : "profiled";
        var tool = Tool.define("read", "read an authorized resource", Slot.class, String.class,
                (context, slot) -> read(context, slot, context.origin().isPresent() ? null : parallel));
        var parent = host.model(request -> {
            var user = caller(users, request);
            if (user.inputs.size() == 1) {
                meet(together);
                if (!user.personal()) return answer(user.mark("answer"));
                return calls(readCall(1), readCall(2), task(user, first), task(user, second));
            }
            if (user.inputs.size() == 2) {
                assertEquals(2, user.output.progress.stream().filter(p -> p.event().isEmpty()).count());
                assertEquals(List.of(first), user.starts);
                user.release.complete(null);
                return answer(user.mark("waiting"));
            }
            return answer(user.mark("answer"));
        });
        var profiled = child(host, users, "profiled", tool).inheritContext().build();
        var blank = child(host, users, "blank", tool).build();
        var spec = AgentSpec.builder().name("personal").model(parent).tools(tool).delegations(profiled, blank).build();
        try (var runtime = host.runtime().maxParallelTools(4).maxParallelChildren(1)
                .contextProvider(context -> {
                    if (context.get(OWNER).isEmpty()) return ContextSnapshot.empty();
                    var user = context.require(OWNER);
                    assertEquals(user.key, context.session());
                    loaded.add(user);
                    return ContextSnapshot.of(user.mark("platform"), List.of(user.mark("profile")));
                }).authorization(access -> access.context().get(OWNER).isPresent()
                        && (access.toolName().equals("read") || access.toolName().equals(DELEGATE)
                        && access.target().filter(Set.of(first, second)::contains).isPresent()))
                .beforeToolCall(access -> {
                    if (access.target().filter(second::equals).isPresent()) {
                        access.context().require(OWNER).occupied.orTimeout(10, TimeUnit.SECONDS).join();
                    }
                    return true;
                }).build()) {
            runTogether(runtime, spec, users);
        } finally {
            users.forEach(user -> user.release.complete(null));
        }
        assertEquals(2, loaded.size());
        assertEquals(Set.of(users.get(0), users.get(1)), Set.copyOf(loaded));
        for (var user : users) {
            user.verifyParent(users, user.personal() ? 3 : 1, user.personal() ? 7 : 1);
            if (!user.personal()) {
                assertTrue(user.output.progress.isEmpty());
                assertTrue(user.result.children().isEmpty());
                assertTrue(user.inputs.getFirst().tools().isEmpty());
                assertTrue(user.reads.isEmpty());
                continue;
            }
            assertEquals(List.of(first, second), user.starts);
            assertEquals(4, user.reads.size());
            assertEquals(2, user.result.children().size());
            for (var input : user.inputs) {
                assertTrue(body(input.messages()).contains(user.mark("profile")));
                assertTrue(body(input.messages()).contains(user.mark("platform")));
            }
            assertEquals(2, user.output.progress.stream().map(ChildProgress::link).distinct().count());
            verifyChild(users, user, first, 3);
            verifyChild(users, user, second, 4);
        }
    }

    private static ToolCall task(User user, String target) {
        return new ToolCall("task-" + target, DELEGATE, """
                {"target":"%s","task":"%s","background":true}
                """.formatted(target, user.mark("task-" + target)));
    }

    private static Delegation.Builder child(PersonalHost host, List<User> users, String name, Tool<Slot, String> tool) {
        var model = host.model(request -> {
            var user = users.stream().filter(u -> request.messages().contains(Message.user(u.mark("task-" + name))))
                    .findFirst().orElseThrow();
            var inputs = user.childInputs.computeIfAbsent(name, k -> new CopyOnWriteArrayList<>());
            inputs.add(request);
            if (inputs.size() == 1) {
                user.starts.add(name);
                user.occupied.complete(null);
                user.release.orTimeout(10, TimeUnit.SECONDS).join();
                return calls(readCall(1));
            }
            return answer(user.mark("reply-" + name));
        });
        return Delegation.to(AgentSpec.builder().name(name).model(model).instructions("read the assigned slot")
                .tools(tool).build()).resumeWith(host.stores.sessions());
    }

    private static void verifyChild(List<User> users, User user, String name, int position) {
        var inputs = user.childInputs.get(name);
        assertEquals(2, inputs.size());
        for (var input : inputs) {
            assertTrue(input.privateContext());
            var content = body(input.messages());
            user.onlyMine(users, content);
            assertFalse(content.contains(user.mark("history")));
            assertFalse(content.contains(user.mark("platform")));
            assertFalse(content.contains(user.mark("input")));
            assertEquals(name.equals("profiled"), content.contains(user.mark("profile")));
        }
        var receipt = Message.toolResult("read-1", user.mark("value-1"));
        assertTrue(inputs.getLast().messages().contains(receipt));
        var child = user.result.children().stream().filter(c -> c.link().position() == position)
                .findFirst().orElseThrow();
        var link = child.link();
        assertTrue(link.background());
        assertEquals(1, link.step());
        assertEquals(RunStatus.COMPLETED, child.status());
        assertEquals(2, child.modelCalls());
        assertEquals(units(2), child.usage());
        var progress = user.output.progress.stream().filter(p -> p.link().equals(link)).toList();
        assertTrue(progress.getFirst().event().isEmpty());
        assertEquals(1, progress.stream().filter(p -> p.event().isEmpty()).count());
        assertEquals(new RunEvent.Started(link.runId()), progress.get(1).event().orElseThrow());
        assertEquals(new RunEvent.Terminal(link.runId(), RunStatus.COMPLETED, 2),
                progress.getLast().event().orElseThrow());
        assertEquals(1, progress.stream().flatMap(p -> p.event().stream())
                .filter(RunEvent.Terminal.class::isInstance).count());
        assertTrue(user.inputs.get(1).messages().contains(Message.toolResult("task-" + name, link.runId().toString())));
        String reply = user.mark("reply-" + name);
        assertEquals(1, user.inputs.getLast().messages().stream()
                .filter(m -> m.text().contains(link.runId().toString()) && m.text().contains(reply)).count());
        var key = new SessionKey(user.key.identity(), name, SESSION);
        user.verifyRead(key, link.runId(), 1);
        var db = user.host.reopen();
        var saved = db.sessions().load(key);
        assertEquals(1, saved.version());
        var entries = saved.transcript().entries();
        assertEquals(List.of(Message.user(user.mark("task-" + name)),
                Message.assistant("", List.of(readCall(1))), receipt, Message.assistant(reply)), entries);
        assertFalse(body(db.sessions().load(user.key).transcript().entries()).contains(reply));
        for (var other : users) {
            var otherKey = new SessionKey(other.key.identity(), name, SESSION);
            if (user != other) assertTrue(db.traces().find(otherKey, link.runId()).isEmpty());
            assertTrue(db.traces().find(other.key, link.runId()).isEmpty());
            assertTrue(db.traces().find(otherKey, user.result.runId()).isEmpty());
        }
        var trace = user.host.verifyTrace(key, link.runId(), child.status(), child.usage());
        trace.ifPresent(value -> {
            var origin = value.spans().getFirst().attributes();
            assertEquals(user.result.runId().toString(), origin.get("parentRunId"));
            assertEquals(link.step(), ((Number) origin.get("parentStep")).intValue());
            assertEquals(position, ((Number) origin.get("parentPosition")).intValue());
            var parent = db.traces().find(user.key, user.result.runId()).orElseThrow();
            assertEquals(link.runId().toString(), toolSpan(parent, position).attributes().get("childRunId"));
        });
    }
}
