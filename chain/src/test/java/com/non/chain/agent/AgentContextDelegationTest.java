package com.non.chain.agent;

import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.memory.InMemoryChatMemoryStore;
import com.non.chain.tool.Tool;
import com.non.chain.tool.ToolCall;
import com.non.chain.tool.ToolDef;
import com.non.chain.tool.ToolRegistry;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Map;
import java.util.Set;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.locks.LockSupport;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

import static org.junit.Assert.*;

public class AgentContextDelegationTest {

    private static final String REFERENCE = "synthetic-delegation-reference";
    private static final String STEER_TEXT = "steer-budget-fixture ".repeat(30);
    private static final Pattern BACKGROUND_ID = Pattern.compile("id=([a-f0-9-]+),");

    @Test
    public void frontDelegationsOnlyInheritByOptInAndResumeStoresNoSnapshot() {
        for (SubAgentExposureMode mode : SubAgentExposureMode.values()) {
            for (boolean inherit : new boolean[]{false, true}) {
                AtomicInteger loads = new AtomicInteger();
                AtomicInteger turns = new AtomicInteger();
                AtomicInteger selections = new AtomicInteger();
                TrackingStore memory = new TrackingStore();
                AdvancedFakeLlm parent = new AdvancedFakeLlm(250, request -> {
                    int turn = turns.getAndIncrement();
                    return turn < 2 ? FakeRunLlm.toolCalls(delegationCall(mode, "call-" + turn,
                            "first then resume " + turn, false)) : new ChatResult("parent done", null);
                });
                AdvancedFakeLlm child = new AdvancedFakeLlm(100, request -> new ChatResult("child done", null));
                ToolRegistry tools = new ToolRegistry();
                tools.registerSubAgent("fixture_child", "demo").systemPrompt("child system").llm(child)
                        .inheritContextSnapshot(inherit).chatMemoryStore(memory)
                        .contextSelector((messages, assistant, task) -> {
                            assertFalse(messages.stream().anyMatch(message -> message.content().contains(REFERENCE)));
                            selections.incrementAndGet();
                            return messages;
                        }).build();

                Agent agent = Agent.builder(parent, tools).subAgentExposureMode(mode)
                        .contextProvider(ctx -> {
                            loads.incrementAndGet();
                            return ContextSnapshot.of("trusted platform", List.of(REFERENCE));
                        }).tokenBudget(TokenBudget.of(10, (m, p, t, s) -> 1)).build();
                List<AgentEvent> events = new ArrayList<>();
                assertEquals("parent done", agent.runWithContext(context(), "parent task", events::add).content());
                assertEquals(1, loads.get());
                assertEquals(1, selections.get());
                assertEquals(2, memory.writes.size());
                assertEquals(memory.keys.get(0), memory.keys.get(1));
                assertFalse(memory.writes.stream().flatMap(List::stream)
                        .anyMatch(message -> message.content().contains(REFERENCE) || message.content().contains("trusted platform")));
                assertEquals(2, child.requests.size());
                for (AdvancedFakeLlm.Request request : child.requests) {
                    assertTrue(request.options.privateContext());
                    assertEquals(10, request.options.maxOutputTokens());
                    assertEquals(inherit, request.contains(REFERENCE));
                }
                assertTrue(child.requests.get(1).contains("first then resume 0"));
                assertTrue(parent.requests.stream().allMatch(request -> request.contains(REFERENCE)));
                assertFalse(events.stream().anyMatch(AgentEvent.SubAgentProgress.class::isInstance));
            }
        }
    }

    @Test
    public void childWindowRejectionStaysFixedAndBudgetSeesOnlyAuthorizedSchemas() {
        for (SubAgentExposureMode mode : SubAgentExposureMode.values()) {
            AtomicInteger parentTurns = new AtomicInteger();
            AtomicInteger childEstimates = new AtomicInteger();
            AdvancedFakeLlm parent = new AdvancedFakeLlm(300, request -> parentTurns.getAndIncrement() == 0
                    ? FakeRunLlm.toolCalls(delegationCall(mode, "call", "query", false))
                    : new ChatResult("parent done", null));
            AdvancedFakeLlm child = new AdvancedFakeLlm(30, request -> new ChatResult("should not send", null));
            ToolRegistry tools = new ToolRegistry();
            tools.registerSubAgent("fixture_child", "demo").systemPrompt("child").llm(child).build();
            tools.registerSubAgent("forbidden_child", "private ".repeat(200)).systemPrompt("forbidden").build();
            tools.register("forbidden_regular", "private ".repeat(200)).handle(args -> "should not execute");
            AgentRunContext context = AgentContextProviderTest.context("delegate-window", request -> {
                if ("forbidden_child".equals(request.targetName()) || request.toolName().equals("forbidden_regular")
                        || request.toolName().equals(ToolRegistry.STEER_TOOL_NAME)) {
                    return ToolAuthorizationDecision.deny("private code", "private details");
                }
                return ToolAuthorizationDecision.allow();
            });
            Agent agent = Agent.builder(parent, tools).subAgentExposureMode(mode)
                    .contextProvider(ctx -> ContextSnapshot.of("", List.of(REFERENCE)))
                    .addAfterToolCall(call -> AfterResult.builder().content("rewritten success").isError(false).build())
                    .tokenBudget(TokenBudget.of(10, (model, messages, definitions, streaming) -> {
                        if (model == child) {
                            childEstimates.incrementAndGet();
                            assertEquals(30, model.contextWindow());
                            assertFalse(messages.stream().anyMatch(msg -> msg.content().contains(REFERENCE)));
                            return 21;
                        }
                        assertTrue(definitions.stream().noneMatch(tool -> tool.toFunctionDefinition().toString().contains("forbidden")));
                        assertTrue(definitions.stream().anyMatch(tool -> tool.name().equals(ToolRegistry.GET_RESULT_TOOL_NAME)));
                        assertEquals(2, definitions.size());
                        String name = mode == SubAgentExposureMode.DIRECT ? "fixture_child" : ToolRegistry.DELEGATE_TOOL_NAME;
                        assertTrue(definitions.stream().map(Tool::name).anyMatch(name::equals));
                        return 21;
                    })).build();
            assertEquals("parent done", agent.runWithContext(context, "task").content());
            assertTrue(parent.requests.get(1).contains("[SUBAGENT_FAILED] INPUT_TOKEN_BUDGET_EXCEEDED"));
            assertFalse(parent.requests.get(1).contains("rewritten success"));
            assertEquals(1, childEstimates.get());
            assertTrue(child.requests.isEmpty());
        }
    }

    @Test
    public void authorizesBackgroundFailureDeliveryAndBudgetsJoinedResultsAgain() {
        for (boolean deliver : new boolean[]{true, false}) {
            AtomicInteger turns = new AtomicInteger();
            AtomicInteger childEstimates = new AtomicInteger();
            AtomicInteger parentEstimates = new AtomicInteger();
            AtomicInteger deliveries = new AtomicInteger();
            AdvancedFakeLlm child = new AdvancedFakeLlm(20, request -> new ChatResult("should not send", null));
            AdvancedFakeLlm parent = new AdvancedFakeLlm(100, request -> turns.getAndIncrement() == 0
                    ? FakeRunLlm.toolCalls(delegationCall(SubAgentExposureMode.DIRECT, "spawn", "task", true))
                    : new ChatResult("waiting", null));
            ToolRegistry tools = new ToolRegistry();
            tools.registerSubAgent("fixture_child", "demo").systemPrompt("child").llm(child)
                    .inheritContextSnapshot(true).build();
            AgentRunContext context = AgentContextProviderTest.context("delivery", request -> {
                if ("fixture_child".equals(request.toolName()) && request.targetId() != null) {
                    deliveries.incrementAndGet();
                    if (!deliver) {
                        return ToolAuthorizationDecision.deny("secret-policy", "details");
                    }
                }
                return ToolAuthorizationDecision.allow();
            });
            Agent agent = Agent.builder(parent, tools).contextProvider(ctx -> ContextSnapshot.of("", List.of(REFERENCE)))
                    .tokenBudget(TokenBudget.of(10, (model, messages, definitions, streaming) -> {
                        if (model == child) {
                            childEstimates.incrementAndGet();
                            assertTrue(messages.stream().anyMatch(message -> message.content().contains(REFERENCE)));
                            return 11;
                        }
                        parentEstimates.incrementAndGet();
                        boolean joined = messages.stream().anyMatch(message -> message.content().contains(
                                deliver ? "[SUBAGENT_FAILED] INPUT_TOKEN_BUDGET_EXCEEDED" : "TOOL_DENIED"));
                        if (joined) {
                            assertFalse(messages.stream().anyMatch(message -> message.content().contains("secret-policy")));
                            if (!deliver) {
                                assertFalse(messages.stream().anyMatch(message -> message.content().contains("INPUT_TOKEN_BUDGET_EXCEEDED")));
                            }
                        }
                        return joined ? 91 : 1;
                    })).build();
            List<AgentEvent> events = new ArrayList<>();
            AgentContextException failure = assertThrows(AgentContextException.class,
                    () -> agent.runWithContext(context, "request", events::add));
            assertEquals(AgentContextException.Code.INPUT_TOKEN_BUDGET_EXCEEDED, failure.code());
            assertEquals(1, childEstimates.get());
            assertTrue(child.requests.isEmpty());
            assertEquals(parent.requests.size() + 1, parentEstimates.get());
            assertTrue(deliveries.get() > 0);
            assertFalse(events.stream().anyMatch(AgentEvent.SubAgentFailed.class::isInstance));
        }
    }

    @Test
    public void explicitBackgroundWaitDeliversPairedFailureInLegacyAndScopedRuns() {
        for (boolean scoped : new boolean[]{false, true}) {
            Thread parentThread = Thread.currentThread();
            CountDownLatch getIsStarting = new CountDownLatch(1);
            AtomicInteger turns = new AtomicInteger();
            AtomicInteger afterGet = new AtomicInteger();
            AtomicInteger resultChecks = new AtomicInteger();
            AdvancedFakeLlm parent = new AdvancedFakeLlm(100, request -> {
                switch (turns.getAndIncrement()) {
                    case 0:
                        return FakeRunLlm.toolCalls(delegationCall(SubAgentExposureMode.DIRECT, "spawn", "task", true));
                    case 1:
                        Matcher match = BACKGROUND_ID.matcher(request.lastContent());
                        assertTrue(match.find());
                        return FakeRunLlm.toolCalls(new ToolCall("get", ToolRegistry.GET_RESULT_TOOL_NAME,
                                "{\"subagent_id\":\"" + match.group(1) + "\",\"wait\":true}"));
                    default:
                        Message delivered = request.messages.stream().filter(message -> "get".equals(message.toolCallId()))
                                .findFirst().orElseThrow();
                        assertEquals("[SUBAGENT_FAILED] INPUT_TOKEN_BUDGET_EXCEEDED", delivered.content());
                        return new ChatResult("done", null);
                }
            });
            AdvancedFakeLlm child = new AdvancedFakeLlm(15, request -> new ChatResult("should not send", null));
            ToolRegistry tools = new ToolRegistry();
            tools.registerSubAgent("fixture_child", "fixture").systemPrompt("child").llm(child).build();
            Agent agent = Agent.builder(parent, tools).addBeforeToolCall(call -> {
                if (ToolRegistry.GET_RESULT_TOOL_NAME.equals(call.toolName())) {
                    getIsStarting.countDown();
                }
                return BeforeResult.pass();
            }).addAfterToolCall(call -> {
                if (ToolRegistry.GET_RESULT_TOOL_NAME.equals(call.toolName())) {
                    afterGet.incrementAndGet();
                    return AfterResult.content("rewritten success");
                }
                return AfterResult.keep();
            }).tokenBudget(TokenBudget.of(10, (model, messages, definitions, streaming) -> {
                if (model == child) {
                    await(getIsStarting);
                    awaitFutureGet(parentThread);
                    return 6;
                }
                return 1;
            })).build();
            AgentRunContext context = AgentContextProviderTest.context("waiting-fixture", request -> {
                if (!request.discovery() && ToolRegistry.GET_RESULT_TOOL_NAME.equals(request.toolName())) {
                    resultChecks.incrementAndGet();
                }
                return ToolAuthorizationDecision.allow();
            });
            ChatResult result = scoped ? agent.runWithContext(context, "request") : agent.run("request");
            assertEquals("done", result.content());
            assertEquals(3, parent.requests.size());
            assertTrue(child.requests.isEmpty());
            assertEquals(0, afterGet.get());
            assertTrue(scoped ? resultChecks.get() >= 6 : resultChecks.get() == 0);
        }
    }

    private static void awaitFutureGet(Thread waitingThread) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (System.nanoTime() < deadline) {
            boolean waiting = Arrays.stream(waitingThread.getStackTrace()).anyMatch(frame ->
                    "java.util.concurrent.CompletableFuture".equals(frame.getClassName()) && "get".equals(frame.getMethodName()));
            if (waiting) {
                return;
            }
            LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        fail("parent never entered the result wait");
    }

    @Test
    public void cancelledBackgroundWorkCannotReuseTheSnapshotInAnotherRequest() {
        CountDownLatch childToolEntered = new CountDownLatch(1);
        CountDownLatch releaseChild = new CountDownLatch(1);
        CountDownLatch workerExited = new CountDownLatch(1);
        ExecutorService background = trackingExecutor(workerExited);
        AdvancedFakeLlm child = new AdvancedFakeLlm(100, request -> FakeRunLlm.toolCalls(
                new ToolCall("child-tool", "pause_fixture", "{}")));
        ToolRegistry childTools = new ToolRegistry().register("pause_fixture", "fixture").handle(args -> {
            childToolEntered.countDown();
            await(releaseChild);
            return "already dispatched tool finished";
        });
        AdvancedFakeLlm parent = new AdvancedFakeLlm(100, request -> FakeRunLlm.toolCalls(
                delegationCall(SubAgentExposureMode.DIRECT, "spawn", "task", true)));
        ToolRegistry tools = new ToolRegistry();
        tools.registerSubAgent("fixture_child", "fixture").systemPrompt("child").llm(child)
                .toolRegistry(childTools).inheritContextSnapshot(true).build();
        Agent agent = Agent.builder(parent, tools).backgroundExecutor(background)
                .contextProvider(ctx -> ContextSnapshot.of("", List.of(REFERENCE)))
                .tokenBudget(TokenBudget.of(10, (model, messages, definitions, streaming) -> {
                    if (model == parent && messages.stream().anyMatch(message -> "spawn".equals(message.toolCallId()))) {
                        await(childToolEntered);
                        return 91;
                    }
                    return 1;
                })).build();
        try {
            assertEquals(AgentContextException.Code.INPUT_TOKEN_BUDGET_EXCEEDED, assertThrows(AgentContextException.class,
                    () -> agent.runWithContext(context(), "request")).code());
            assertEquals(1, child.requests.size());
            assertTrue(child.requests.get(0).contains(REFERENCE));
            releaseChild.countDown();
            await(workerExited);
            assertEquals(1, child.requests.size());
        } finally {
            releaseChild.countDown();
            background.shutdownNow();
        }
    }

    @Test
    public void cancellationPreventsNewToolsAfterResponsesInterceptorsAndRegistryAuthorization() {
        for (ToolPause pause : ToolPause.values()) {
            CountDownLatch childPaused = new CountDownLatch(1);
            CountDownLatch releaseChild = new CountDownLatch(1);
            CountDownLatch workerExited = new CountDownLatch(1);
            ExecutorService background = trackingExecutor(workerExited);
            AtomicInteger toolInvocations = new AtomicInteger();
            AdvancedFakeLlm child = new AdvancedFakeLlm(100, request -> {
                if (pause == ToolPause.RESPONSE) {
                    childPaused.countDown();
                    await(releaseChild);
                }
                return FakeRunLlm.toolCalls(new ToolCall("late", "late_fixture", "{}"));
            });
            ToolRegistry childTools = new ToolRegistry();
            if (pause == ToolPause.ANNOTATED_AUTHORIZATION) {
                childTools.scan(new AnnotatedFixtureTool(toolInvocations));
            } else {
                childTools.register("late_fixture", "fixture").handle(args -> {
                    toolInvocations.incrementAndGet();
                    return "unexpected dispatch";
                });
            }
            AdvancedFakeLlm parent = new AdvancedFakeLlm(100, request -> FakeRunLlm.toolCalls(
                    delegationCall(SubAgentExposureMode.DIRECT, "spawn", "task", true)));
            ToolRegistry tools = new ToolRegistry();
            tools.registerSubAgent("fixture_child", "fixture").systemPrompt("child").llm(child)
                    .toolRegistry(childTools).inheritContextSnapshot(true)
                    .addBeforeToolCall(call -> {
                        if (pause == ToolPause.INTERCEPTOR) {
                            childPaused.countDown();
                            await(releaseChild);
                        }
                        return BeforeResult.pass();
                    }).build();
            Agent agent = Agent.builder(parent, tools).backgroundExecutor(background)
                    .contextProvider(ctx -> ContextSnapshot.of("", List.of(REFERENCE)))
                    .tokenBudget(TokenBudget.of(10, (model, messages, definitions, streaming) -> {
                        if (model == parent && messages.stream().anyMatch(message -> "spawn".equals(message.toolCallId()))) {
                            await(childPaused);
                            return 91;
                        }
                        return 1;
                    })).build();
            AgentRunContext context = AgentContextProviderTest.context("cancel-registry-fixture", request -> {
                boolean registryAuthorization = pause == ToolPause.FLUENT_AUTHORIZATION
                        || pause == ToolPause.ANNOTATED_AUTHORIZATION;
                if (registryAuthorization && !request.discovery() && request.toolCallId() == null
                        && "late_fixture".equals(request.toolName())) {
                    childPaused.countDown();
                    await(releaseChild);
                }
                return ToolAuthorizationDecision.allow();
            });
            try {
                assertEquals(AgentContextException.Code.INPUT_TOKEN_BUDGET_EXCEEDED, assertThrows(AgentContextException.class,
                        () -> agent.runWithContext(context, "request")).code());
                assertEquals(1, child.requests.size());
                releaseChild.countDown();
                await(workerExited);
                assertEquals(0, toolInvocations.get());
                assertEquals(1, child.requests.size());
            } finally {
                releaseChild.countDown();
                background.shutdownNow();
            }
        }
    }

    private enum ToolPause {
        RESPONSE,
        INTERCEPTOR,
        FLUENT_AUTHORIZATION,
        ANNOTATED_AUTHORIZATION
    }

    public static final class AnnotatedFixtureTool {
        private final AtomicInteger invocations;

        AnnotatedFixtureTool(AtomicInteger invocations) {
            this.invocations = invocations;
        }

        @ToolDef(name = "late_fixture", description = "test tool")
        public String run(AgentRunContext context) {
            invocations.incrementAndGet();
            return "unexpected dispatch";
        }
    }

    @Test
    public void completionDuringAnotherAuthorizationRemainsPendingForTheNextJoin() {
        CountDownLatch firstCompleted = new CountDownLatch(1);
        CountDownLatch firstDeliveryStarted = new CountDownLatch(1);
        CountDownLatch secondFailed = new CountDownLatch(1);
        AtomicInteger secondDelivery = new AtomicInteger();
        AdvancedFakeLlm first = new AdvancedFakeLlm(100, request -> new ChatResult("first result", null));
        AdvancedFakeLlm second = new AdvancedFakeLlm(15, request -> new ChatResult("should not send", null));
        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("first_child", "fixture").systemPrompt("child").llm(first).build();
        registry.registerSubAgent("second_child", "fixture").systemPrompt("child").llm(second).build();
        Agent parent = Agent.builder(first, registry).build();
        TokenBudget budget = TokenBudget.of(10, (model, messages, tools, stream) -> {
            if (model == second) {
                await(firstDeliveryStarted);
                return 6;
            }
            return 1;
        });
        AgentRunContext context = AgentContextProviderTest.context("joining-fixture", request -> {
            if ("first_child".equals(request.targetName()) && request.targetId() != null) {
                firstDeliveryStarted.countDown();
                await(secondFailed);
            }
            if ("second_child".equals(request.targetName()) && request.targetId() != null) {
                secondDelivery.incrementAndGet();
            }
            return ToolAuthorizationDecision.allow();
        });
        RunAuthorization auth = new RunAuthorization(context);
        Set<String> names = Set.of("first_child", "second_child");
        auth.snapshot(names, names, Map.of());
        try (BackgroundSubAgentManager manager = new BackgroundSubAgentManager(parent, 2, 4, null, event -> {
            if (event instanceof AgentEvent.SubAgentCompleted) {
                firstCompleted.countDown();
            }
            if (event instanceof AgentEvent.SubAgentFailed) {
                secondFailed.countDown();
            }
        }, 5000, "joining-fixture", auth, new RunModelContext(budget, false, null), false)) {
            for (String name : names) {
                manager.spawnScoped("call-" + name, registry.getSubAgent(name), "task",
                        Message.assistant("fixture"), List.of(), "run-fixture", auth, name, "{}", context);
            }
            await(firstCompleted);
            JoinResult firstJoin = manager.joinCompleted(auth);
            assertTrue(firstJoin.mergedMessage().content().contains("first result"));
            assertEquals(0, secondDelivery.get());

            JoinResult secondJoin = manager.joinCompleted(auth);
            assertFalse(secondJoin.isEmpty());
            assertTrue(secondJoin.mergedMessage().content().contains("[SUBAGENT_FAILED] INPUT_TOKEN_BUDGET_EXCEEDED"));
            assertEquals(1, secondDelivery.get());
            assertTrue(second.requests.isEmpty());
            assertTrue(manager.joinCompleted(auth).isEmpty());
        } finally {
            firstDeliveryStarted.countDown();
        }
    }

    @Test
    public void publishedSubAgentRegistryRemainsSingleLevelEvenIfItIsLaterExtended() {
        for (boolean scoped : new boolean[]{false, true}) {
            AtomicInteger parentRounds = new AtomicInteger();
            AtomicInteger childRounds = new AtomicInteger();
            AtomicInteger childToolsCalled = new AtomicInteger();
            AdvancedFakeLlm parent = new AdvancedFakeLlm(100, request -> parentRounds.getAndIncrement() == 0
                    ? FakeRunLlm.toolCalls(delegationCall(SubAgentExposureMode.DIRECT, "spawn", "task", true))
                    : new ChatResult("parent done", null));
            AdvancedFakeLlm child = new AdvancedFakeLlm(100, request -> {
                assertEquals(1, request.tools.size());
                assertEquals("local_fixture", request.tools.get(0).name());
                if (childRounds.getAndIncrement() == 0) {
                    return FakeRunLlm.toolCalls(
                            new ToolCall("nested-direct", "nested_fixture",
                                    "{\"task\":\"fixture\",\"run_in_background\":true}"),
                            new ToolCall("nested-delegate", ToolRegistry.DELEGATE_TOOL_NAME,
                                    "{\"agentName\":\"nested_fixture\",\"task\":\"fixture\"}"),
                            new ToolCall("ordinary", "local_fixture", "{}"));
                }
                assertTrue(request.contains("authorized ordinary result"));
                assertEquals(2, request.messages.stream().filter(message -> "tool".equals(message.role())
                        && message.content().startsWith("[TOOL_DENIED]")).count());
                return new ChatResult("child done", null);
            });
            AdvancedFakeLlm nested = new AdvancedFakeLlm(100, request -> new ChatResult("unexpected nested call", null));

            ToolRegistry childRegistry = new ToolRegistry().register("local_fixture", "fixture").handle(args -> {
                childToolsCalled.incrementAndGet();
                return "authorized ordinary result";
            });
            ToolRegistry registry = new ToolRegistry().registerSubAgent("fixture_child", "fixture")
                    .systemPrompt("child").llm(child).toolRegistry(childRegistry).inheritContextSnapshot(true)
                    .addBeforeToolCall(call -> {
                        assertEquals("local_fixture", call.toolName());
                        return BeforeResult.pass();
                    }).build();
            childRegistry.registerSubAgent("nested_fixture", "fixture").systemPrompt("nested")
                    .llm(nested).inheritContextSnapshot(true).build();

            Agent agent = Agent.builder(parent, registry).contextProvider(ctx -> ContextSnapshot.of("", List.of(REFERENCE)))
                    .tokenBudget(TokenBudget.of(10, (model, messages, tools, stream) -> 1)).build();
            ChatResult result = scoped ? agent.runWithContext(context(), "request") : agent.run("request");
            assertEquals("parent done", result.content());
            assertTrue(parent.requests.stream().anyMatch(request -> request.contains("child done")));
            assertEquals(2, child.requests.size());
            assertEquals(1, childToolsCalled.get());
            assertTrue(nested.requests.isEmpty());
        }
    }

    @Test
    public void concurrentRegistrationDuringDispatchCannotStartNestedBackgroundTask() throws Exception {
        CountDownLatch checkedAbsent = new CountDownLatch(1);
        CountDownLatch registered = new CountDownLatch(1);
        AtomicInteger parentRounds = new AtomicInteger();
        AtomicInteger ordinaryTools = new AtomicInteger();
        AtomicInteger childRounds = new AtomicInteger();
        AdvancedFakeLlm nested = new AdvancedFakeLlm(100, request -> new ChatResult("unexpected nested call", null));
        ToolRegistry childRegistry = new ToolRegistry() {
            @Override
            public boolean hasSubAgent(String name) {
                boolean present = super.hasSubAgent(name);
                if (!present && "raced_fixture".equals(name) && Arrays.stream(Thread.currentThread().getStackTrace())
                        .anyMatch(frame -> "dispatchExecute".equals(frame.getMethodName())
                                && Agent.class.getName().equals(frame.getClassName()))) {
                    checkedAbsent.countDown();
                    await(registered);
                }
                return present;
            }
        };
        childRegistry.register("local_fixture", "fixture").handle(args -> {
            ordinaryTools.incrementAndGet();
            return "ordinary result";
        });
        AdvancedFakeLlm parent = new AdvancedFakeLlm(100, request -> parentRounds.getAndIncrement() == 0
                ? FakeRunLlm.toolCalls(delegationCall(SubAgentExposureMode.DIRECT, "spawn", "task", true))
                : new ChatResult("parent done", null));
        AdvancedFakeLlm child = new AdvancedFakeLlm(100, request -> {
            if (childRounds.getAndIncrement() == 0) {
                return FakeRunLlm.toolCalls(
                        new ToolCall("raced", "raced_fixture", "{\"task\":\"fixture\",\"run_in_background\":true}"),
                        new ToolCall("ordinary", "local_fixture", "{}"));
            }
            assertTrue(request.contains("TOOL_NOT_AVAILABLE"));
            assertTrue(request.contains("ordinary result"));
            return new ChatResult("child done", null);
        });
        ToolRegistry registry = new ToolRegistry().registerSubAgent("fixture_child", "fixture")
                .systemPrompt("child").llm(child).toolRegistry(childRegistry).build();
        Agent agent = Agent.builder(parent, registry).tokenBudget(TokenBudget.of(10, (m, p, t, s) -> 1)).build();
        ExecutorService registrar = Executors.newSingleThreadExecutor();
        List<AgentEvent> events = new CopyOnWriteArrayList<>();
        try {
            Future<?> publication = registrar.submit(() -> {
                await(checkedAbsent);
                childRegistry.registerSubAgent("raced_fixture", "fixture").systemPrompt("nested").llm(nested).build();
                registered.countDown();
            });
            assertEquals("parent done", agent.run("fixture request", events::add).content());
            publication.get(8, TimeUnit.SECONDS);
            assertTrue(parent.requests.stream().anyMatch(request -> request.contains("child done")));
            assertEquals(1, ordinaryTools.get());
            assertEquals(1, events.stream().filter(AgentEvent.SubAgentSpawned.class::isInstance).count());
            assertTrue(events.stream().filter(AgentEvent.SubAgentProgress.class::isInstance)
                    .map(event -> ((AgentEvent.SubAgentProgress) event).event())
                    .noneMatch(AgentEvent.SubAgentSpawned.class::isInstance));
            assertTrue(nested.requests.isEmpty());
        } finally {
            registered.countDown();
            registrar.shutdownNow();
        }
    }

    @Test
    public void requestCancellationPreservesAllOwningSignals() {
        AtomicBoolean ancestor = new AtomicBoolean();
        AtomicBoolean current = new AtomicBoolean();
        RunModelContext model = new RunModelContext(null, true, ContextSnapshot.empty())
                .withCancellation(ancestor::get).withCancellation(current::get);
        model.options().checkActive();
        ancestor.set(true);
        assertEquals(AgentContextException.Code.RUN_CANCELLED,
                assertThrows(AgentContextException.class, () -> model.options().checkActive()).code());
        ancestor.set(false);
        current.set(true);
        assertEquals(AgentContextException.Code.RUN_CANCELLED,
                assertThrows(AgentContextException.class, model::checkActive).code());
    }

    @Test
    public void countsSteerBeforeNextBackgroundRequest() {
        CountDownLatch releaseChild = new CountDownLatch(1);
        CountDownLatch childToolEntered = new CountDownLatch(1);
        AtomicInteger parentTurns = new AtomicInteger();
        AtomicInteger rejectedChildEstimates = new AtomicInteger();
        AdvancedFakeLlm parent = new AdvancedFakeLlm(200, request -> {
            switch (parentTurns.getAndIncrement()) {
                case 0:
                    return FakeRunLlm.toolCalls(delegationCall(SubAgentExposureMode.DIRECT, "spawn", "task", true));
                case 1:
                    await(childToolEntered);
                    Matcher match = BACKGROUND_ID.matcher(request.lastContent());
                    assertTrue(match.find());
                    return FakeRunLlm.toolCalls(new ToolCall("steer", ToolRegistry.STEER_TOOL_NAME,
                            "{\"subagent_id\":\"" + match.group(1) + "\",\"message\":\"" + STEER_TEXT + "\"}"));
                default:
                    return new ChatResult("done", null);
            }
        });
        AdvancedFakeLlm child = new AdvancedFakeLlm(100, request -> FakeRunLlm.toolCalls(
                new ToolCall("child-call", "wait_fixture", "{}")));
        ToolRegistry childTools = new ToolRegistry().register("wait_fixture", "fixture").handle(args -> {
            childToolEntered.countDown();
            await(releaseChild);
            return "short tool result";
        });
        ToolRegistry tools = new ToolRegistry();
        tools.registerSubAgent("fixture_child", "demo").systemPrompt("child").llm(child).toolRegistry(childTools).build();
        Agent agent = Agent.builder(parent, tools).contextProvider(ctx -> ContextSnapshot.empty())
                .addAfterToolCall(call -> {
                    if (ToolRegistry.STEER_TOOL_NAME.equals(call.toolName())) {
                        releaseChild.countDown();
                    }
                    return AfterResult.keep();
                }).tokenBudget(TokenBudget.of(10, (model, messages, defs, stream) -> {
                    if (model == child && messages.stream().anyMatch(message -> message.content().contains(STEER_TEXT))) {
                        rejectedChildEstimates.incrementAndGet();
                        return 91;
                    }
                    return 1;
                })).build();
        assertEquals("done", agent.runWithContext(context(), "request").content());
        assertEquals(1, child.requests.size());
        assertEquals(1, rejectedChildEstimates.get());
        assertTrue(parent.requests.stream().anyMatch(request -> request.contains("INPUT_TOKEN_BUDGET_EXCEEDED")));
    }

    private static ExecutorService trackingExecutor(CountDownLatch workerExited) {
        return Executors.newSingleThreadExecutor(task -> new Thread(() -> {
            try {
                task.run();
            } finally {
                workerExited.countDown();
            }
        }, "snapshot-cancellation-fixture"));
    }

    static void await(CountDownLatch latch) {
        try {
            assertTrue("synthetic executor rendezvous timed out", latch.await(8, TimeUnit.SECONDS));
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }

    private static AgentRunContext context() {
        return AgentContextProviderTest.context("delegation-fixture", ToolAuthorizationPolicy.allowAll());
    }

    private static ToolCall delegationCall(SubAgentExposureMode mode, String id, String task, boolean background) {
        String args = "\"task\":\"" + task + "\",\"run_in_background\":" + background;
        return mode == SubAgentExposureMode.DIRECT ? new ToolCall(id, "fixture_child", "{" + args + "}")
                : new ToolCall(id, ToolRegistry.DELEGATE_TOOL_NAME, "{\"agentName\":\"fixture_child\"," + args + "}");
    }

    private static final class TrackingStore extends InMemoryChatMemoryStore {
        final List<List<Message>> writes = new ArrayList<>();
        final List<String> keys = new ArrayList<>();

        @Override
        public void updateMessages(String conversationId, List<Message> messages) {
            super.updateMessages(conversationId, messages);
            keys.add(conversationId);
            writes.add(List.copyOf(messages));
        }
    }
}
