package com.non.chain.agent;

import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.memory.InMemoryChatMemoryStore;
import com.non.chain.tool.ToolCall;
import com.non.chain.tool.ToolRegistry;
import com.non.chain.trace.InMemoryTraceStore;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static com.non.chain.agent.AgentContextDelegationTest.await;
import static org.junit.Assert.*;

public class AgentContextConcurrencyTest {

    private static final RunContextKey<String> STORAGE_KEY = RunContextKey.of("storage-key", String.class);

    @Test
    public void sharesAnAgentAcrossPrivateUsersAndLegacyWithParallelToolsAndQueuedDelegation() throws Exception {
        verifyConcurrentRuns(false);
        verifyConcurrentRuns(true);
    }

    private static void verifyConcurrentRuns(boolean queueOptIn) throws Exception {
        String firstChild = queueOptIn ? "fixture_child_default" : "fixture_child";
        String queuedChild = queueOptIn ? "fixture_child" : "fixture_child_default";
        CyclicBarrier simultaneouslyInModel = new CyclicBarrier(3);
        UserFixture alpha = new UserFixture("alpha");
        UserFixture beta = new UserFixture("beta");
        Map<String, UserFixture> users = Map.of(alpha.user, alpha, beta.user, beta);
        InMemoryChatMemoryStore history = new InMemoryChatMemoryStore();
        InMemoryTraceStore traces = new InMemoryTraceStore();
        AgentContextPrivacyTest.CountingCallback callback = new AgentContextPrivacyTest.CountingCallback();
        AtomicInteger loads = new AtomicInteger();
        for (UserFixture user : users.values()) {
            history.updateMessages(user.key, List.of(Message.user("history-" + user.user)));
        }

        AdvancedFakeLlm parent = new AdvancedFakeLlm(300, request -> {
            if (request.options == null) {
                meet(simultaneouslyInModel);
                return new ChatResult("legacy-answer", "legacy-thinking");
            }
            UserFixture user = request.contains("request-alpha") ? alpha : beta;
            int round = user.parentRounds.getAndIncrement();
            assertTrue(request.contains(user.snapshot));
            assertFalse(request.contains(user == alpha ? beta.snapshot : alpha.snapshot));
            assertTrue(request.contains("history-" + user.user));
            assertFalse(request.contains("history-" + (user == alpha ? beta.user : alpha.user)));
            if (round == 0) {
                meet(simultaneouslyInModel);
                return FakeRunLlm.toolCalls(
                        new ToolCall("owner-1", "owner_fixture", "{}"),
                        new ToolCall("owner-2", "owner_fixture", "{}"),
                        background("spawn-1", user, "one"),
                        background("spawn-2", user, "two"));
            }
            if (round == 1) {
                await(user.firstChildEntered);
                assertEquals("a second child must queue while the first is blocked", 1, user.childStarts.get());
                assertTrue(request.contains("owner-output-" + user.user));
                assertFalse(request.contains("owner-output-" + (user == alpha ? beta.user : alpha.user)));
                user.parentReachedSecondRound.countDown();
                return new ChatResult("provisional", null);
            }
            assertTrue(request.contains("child-output-one-" + user.user));
            assertTrue(request.contains("child-output-two-" + user.user));
            assertFalse(request.contains("child-output-one-" + (user == alpha ? beta.user : alpha.user)));
            return new ChatResult("final-" + user.user, null);
        });

        AdvancedFakeLlm child = new AdvancedFakeLlm(150, request -> {
            UserFixture user = request.contains("child-task-one-alpha") || request.contains("child-task-two-alpha")
                    ? alpha : beta;
            boolean optedIn = request.contains("child-task-one-" + user.user);
            assertEquals(optedIn, request.contains(user.snapshot));
            assertFalse(request.contains(user == alpha ? beta.snapshot : alpha.snapshot));
            assertTrue(request.options.privateContext());
            if (!request.contains("child-owner-" + user.user)) {
                user.childStarts.incrementAndGet();
                user.firstChildEntered.countDown();
                await(user.parentReachedSecondRound);
                return FakeRunLlm.toolCalls(new ToolCall("owner-child", "child_owner_fixture", "{}"));
            }
            String suffix = request.contains("child-task-one-" + user.user) ? "one" : "two";
            assertTrue(request.contains("child-task-" + suffix + "-" + user.user));
            return new ChatResult("child-output-" + suffix + "-" + user.user, null);
        });

        ToolRegistry childTools = new ToolRegistry().register("child_owner_fixture", "demo").handle(args -> {
            UserFixture user = users.get(args.runContext().identity().userId());
            assertEquals(user.key, args.runContext().require(STORAGE_KEY));
            user.childHandlers.incrementAndGet();
            return "child-owner-" + user.user;
        });
        ToolRegistry registry = new ToolRegistry();
        registry.register("owner_fixture", "demo").handle(args -> {
            UserFixture user = users.get(args.runContext().identity().userId());
            assertEquals("same-external-session", args.runContext().identity().sessionId());
            assertEquals(user.key, args.runContext().require(STORAGE_KEY));
            user.parentHandlers.incrementAndGet();
            meet(user.parallelTools);
            return "owner-output-" + user.user;
        });
        registry.registerSubAgent("fixture_child", "demo").systemPrompt("child system").llm(child)
                .toolRegistry(childTools).inheritContextSnapshot(true).build();
        registry.registerSubAgent("fixture_child_default", "demo").systemPrompt("child system").llm(child)
                .toolRegistry(childTools).build();

        ExecutorService runThreads = Executors.newFixedThreadPool(3);
        ExecutorService toolThreads = Executors.newFixedThreadPool(8);
        try {
            Agent agent = Agent.builder(parent, registry).maxBackgroundRunning(1).executor(toolThreads)
                    .trace(traces).callback(callback)
                    .addBeforeToolCall(call -> {
                        if (queuedChild.equals(call.toolName())) {
                            await(users.get(call.runContext().identity().userId()).firstSpawnAccepted);
                        }
                        return BeforeResult.pass();
                    })
                    .addAfterToolCall(call -> {
                        if (firstChild.equals(call.toolName())) {
                            users.get(call.runContext().identity().userId()).firstSpawnAccepted.countDown();
                        }
                        return AfterResult.keep();
                    })
                    .contextProvider(ctx -> {
                        loads.incrementAndGet();
                        UserFixture user = users.get(ctx.identity().userId());
                        assertEquals(user.key, ctx.require(STORAGE_KEY));
                        return ContextSnapshot.of("", List.of(user.snapshot));
                    }).build();
            Future<ChatResult> a = runThreads.submit(() -> run(agent, history, alpha));
            Future<ChatResult> b = runThreads.submit(() -> run(agent, history, beta));
            List<AgentEvent> legacyEvents = new ArrayList<>();
            Future<ChatResult> legacy = runThreads.submit(() -> agent.run(List.of(Message.user("legacy")), legacyEvents::add));

            ChatResult resultA = a.get(15, TimeUnit.SECONDS);
            ChatResult resultB = b.get(15, TimeUnit.SECONDS);
            ChatResult legacyResult = legacy.get(15, TimeUnit.SECONDS);
            assertEquals("final-alpha", resultA.content());
            assertEquals("final-beta", resultB.content());
            assertEquals("legacy-answer", legacyResult.content());
            assertEquals(2, loads.get());
            assertEquals(2, callback.count.get());
            assertTrue(legacyEvents.stream().anyMatch(AgentEvent.TextDelta.class::isInstance));
            assertTrue(legacyEvents.stream().anyMatch(AgentEvent.ThinkingDelta.class::isInstance));
            assertTrue(traces.getTrace(legacyResult.runtimeId()).orElseThrow().toJson().contains("legacy-answer"));

            for (UserFixture user : users.values()) {
                assertEquals(2, user.parentHandlers.get());
                assertEquals(2, user.childHandlers.get());
                assertEquals(2, user.childStarts.get());
                assertEquals(3, user.parentRounds.get());
                assertTrue(user.events.stream().allMatch(event -> event instanceof AgentEvent.RoundStart
                        || event instanceof AgentEvent.RoundEnd || event instanceof AgentEvent.Complete));
                assertEquals(List.of("history-" + user.user, "request-" + user.user, "final-" + user.user),
                        history.getMessages(user.key).stream().map(Message::content).collect(java.util.stream.Collectors.toList()));
            }
            assertEquals(1, traces.getTrace(resultA.runtimeId()).orElseThrow().spans().size());
            assertEquals(1, traces.getTrace(resultB.runtimeId()).orElseThrow().spans().size());
        } finally {
            runThreads.shutdownNow();
            toolThreads.shutdownNow();
        }
    }

    private static ChatResult run(Agent agent, InMemoryChatMemoryStore history, UserFixture user) {
        AgentRunContext context = AgentRunContext.builder().identity(AgentRunContext.RunIdentity.builder()
                .userId(user.user).sessionId("same-external-session").build())
                .policy(ToolAuthorizationPolicy.allowAll()).put(STORAGE_KEY, user.key).build();
        List<Message> input = history.getMessages(context.require(STORAGE_KEY));
        input.add(Message.user("request-" + user.user));
        ChatResult result = agent.runWithContext(context, input, user.events::add);
        input.add(result.toMessage());
        history.updateMessages(context.require(STORAGE_KEY), input);
        return result;
    }

    private static ToolCall background(String id, UserFixture user, String label) {
        String name = "one".equals(label) ? "fixture_child" : "fixture_child_default";
        return new ToolCall(id, name, "{\"task\":\"child-task-" + label + "-" + user.user
                + "\",\"run_in_background\":true}");
    }

    private static void meet(CyclicBarrier barrier) {
        try {
            barrier.await(8, TimeUnit.SECONDS);
        } catch (Exception error) {
            throw new AssertionError(error);
        }
    }

    private static final class UserFixture {
        final String user;
        final String key;
        final String snapshot;
        final CyclicBarrier parallelTools = new CyclicBarrier(2);
        final AtomicInteger parentRounds = new AtomicInteger();
        final AtomicInteger parentHandlers = new AtomicInteger();
        final AtomicInteger childStarts = new AtomicInteger();
        final AtomicInteger childHandlers = new AtomicInteger();
        final CountDownLatch firstSpawnAccepted = new CountDownLatch(1);
        final CountDownLatch firstChildEntered = new CountDownLatch(1);
        final CountDownLatch parentReachedSecondRound = new CountDownLatch(1);
        final List<AgentEvent> events = new ArrayList<>();

        UserFixture(String user) {
            this.user = user;
            this.key = "validated-fixture-key-" + user;
            this.snapshot = "private-snapshot-" + user;
        }
    }
}
