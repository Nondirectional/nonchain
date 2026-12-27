package io.github.nondirectional.nonchain.examples.agent;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.*;

import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.BrokenBarrierException;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicInteger;

public final class SharedAssistant {
    private SharedAssistant() {}

    private static final ResourceKey<LongTermMemory> MEMORY = ResourceKey.of("preferences", LongTermMemory.class);
    private static final ResourceKey<String> CONSENT = ResourceKey.of("approved-drink", String.class);
    private static final List<String> DRINKS = List.of("绿茶", "咖啡", "红茶", "水");
    static final String QUESTION = "我喜欢喝什么？";

    record User(RunResult saved, RunResult recall, List<RunEvent> events, Session home, Session next,
                boolean traceFound) {}
    record Demo(List<User> users, boolean foreignTraceFound, RunResult conflict, int writesDuringConflict,
                List<RunStatus> terminals) {}

    private static boolean authorized(ToolAccess access) {
        var approved = access.context().get(CONSENT);
        return access.toolName().equals("remember") && access.target().orElse("").equals("drink")
                && approved.isPresent() && (access.discovery()
                || approved.get().equals(access.arguments().get("text"))
                && BigInteger.ZERO.equals(access.arguments().get("expectedVersion")));
    }

    private static RunRequest.Builder request(RunIdentity owner, LongTermMemory memory, String session) {
        return RunRequest.builder().identity(owner).sessionId(session).resource(MEMORY, memory);
    }

    private static ModelResponse reply(ModelRequest request, CyclicBarrier both) {
        var messages = request.messages();
        var last = messages.getLast();
        if (last.role() == Message.Role.TOOL) return ModelResponse.text(last.text());
        if (last.text().equals(QUESTION)) {
            if (messages.stream().anyMatch(m -> m.text().startsWith("记住我偏好"))) {
                throw new IllegalStateException("Unexpected prior conversation");
            }
            var choices = DRINKS.stream().filter(drink ->
                    messages.stream().anyMatch(m -> m.text().contains(drink))).toList();
            return ModelResponse.text(choices.size() == 1 ? choices.getFirst() : "未确定");
        }
        var drink = DRINKS.stream().filter(d -> last.text().equals("记住我偏好" + d)).findFirst().orElseThrow();
        if (drink.equals("绿茶") || drink.equals("咖啡")) {
            try {
                both.await(5, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                throw new IllegalStateException(e);
            } catch (BrokenBarrierException | TimeoutException e) {
                throw new IllegalStateException(e);
            }
        }
        return ModelResponse.tools(List.of(new ToolCall("save", "remember", """
                {"key":"drink","expectedVersion":0,"text":"%s"}
                """.formatted(drink))));
    }

    static Demo run() {
        var owners = List.of(new RunIdentity("team", "alice"), new RunIdentity("team", "bob"),
                new RunIdentity("other", "alice"));
        var memory = LongTermMemory.inMemory((context, operation, key) -> key.equals("drink") && switch (operation) {
            case RECALL -> true;
            case REMEMBER -> context.get(CONSENT).isPresent();
            default -> false;
        });
        var preferences = PersonalContext.builder().memory(MEMORY, "drink").build();
        var sessions = new InMemorySessionStore();
        var traces = new InMemoryTraceStore(16);
        var both = new CyclicBarrier(2);
        var agent = AgentSpec.builder().name("personal").model(new LocalModel(r -> reply(r, both)))
                .tools(preferences.rememberTool()).build();
        var competing = new SessionKey(new RunIdentity("team", "carol"), agent.name(), "home");
        var attempts = new AtomicInteger();
        try (var runtime = AgentRuntime.builder().sessionStore(sessions).telemetry(Telemetry.metadata(traces))
                .maxConcurrentAsyncRuns(3).contextProvider(preferences).authorization(SharedAssistant::authorized)
                .beforeToolCall(access -> {
                    if (access.context().session().equals(competing)) attempts.incrementAndGet();
                    return true;
                }).build()) {
            var handles = new ArrayList<RunHandle>();
            var listeners = new ArrayList<List<RunEvent>>();
            for (int i = 0; i < owners.size(); i++) {
                String drink = DRINKS.get(i);
                var save = request(owners.get(i), memory, "home")
                        .resource(CONSENT, drink).input("记住我偏好" + drink).build();
                var events = new ArrayList<RunEvent>();
                listeners.add(events);
                handles.add(runtime.start(agent, save, events::add));
            }
            var saved = handles.stream().map(RunHandle::await).toList();
            var users = new ArrayList<User>();
            for (int i = 0; i < owners.size(); i++) {
                var owner = owners.get(i);
                var home = new SessionKey(owner, agent.name(), "home");
                var next = request(owner, memory, "new").input(QUESTION).build();
                var recall = runtime.run(agent, next);
                users.add(new User(saved.get(i), recall, List.copyOf(listeners.get(i)), sessions.load(home),
                        sessions.load(SessionKey.of(agent, next)), traces.find(home, saved.get(i).runId()).isPresent()));
            }
            boolean leaked = traces.find(users.getLast().home().key(), saved.getFirst().runId()).isPresent();

            // Another writer advances the session version between the answer and its required append.
            var terminals = new ArrayList<RunStatus>();
            var stale = request(competing.identity(), memory, competing.sessionId()).resource(CONSENT, "水")
                    .input("记住我偏好水").onEvent(event -> {
                        if (event instanceof RunEvent.ModelFinished done && done.reason() == StopReason.STOP) {
                            sessions.clear(competing, 0);
                        }
                        if (event instanceof RunEvent.Terminal end) terminals.add(end.status());
                    }).build();
            var conflict = runtime.run(agent, stale);
            return new Demo(List.copyOf(users), leaked, conflict, attempts.get(), List.copyOf(terminals));
        }
    }

    public static void main(String[] args) {
        var demo = run();
        for (var user : demo.users()) System.out.println(user.recall().output());
        System.out.println(demo.conflict().failure().orElseThrow() + "，写入 " + demo.writesDuringConflict() + " 次");
    }
}
