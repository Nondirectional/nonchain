package com.non.chain.agent;

import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.callback.ChainTrace;
import com.non.chain.tool.ToolCall;
import com.non.chain.tool.ToolRegistry;
import com.non.chain.trace.InMemoryTraceStore;
import com.non.chain.trace.Trace;
import com.non.chain.trace.TraceSerializer;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class AgentDelegationAuthorizationTest {

    private static final String HANDLE = "RES_SECRET_c3d4";
    private static final RunContextKey<String> RESOURCE = RunContextKey.of("resource", String.class);

    private static AgentRunContext context(String user, String session, ToolAuthorizationPolicy policy) {
        return AgentRunContext.builder()
                .identity(AgentRunContext.RunIdentity.builder().userId(user).sessionId(session).build())
                .policy(policy)
                .put(RESOURCE, user.equals("user-A") ? "HANDLE_A" : "HANDLE_B")
                .build();
    }

    private static String argumentNames(List<com.non.chain.tool.Tool> tools) {
        List<String> names = new ArrayList<>();
        for (com.non.chain.tool.Tool t : tools) names.add(t.name());
        return names.toString();
    }

    @Test
    public void directDelegationFiltersTargetsAndRevokesBackgroundSpawn() {
        AtomicInteger childCalls = new AtomicInteger();
        ToolRegistry childTools = new ToolRegistry();
        childTools.register("child_echo", "子工具").handle(args -> {
            childCalls.incrementAndGet();
            return "child-ok";
        });
        FakeRunLlm childLlm = new FakeRunLlm(new ChatResult("child-ok", null));
        ToolRegistry parentTools = new ToolRegistry();
        parentTools.registerSubAgent("writer", "写手")
                .systemPrompt("你是子代理")
                .llm(childLlm)
                .toolRegistry(childTools)
                .build();
        parentTools.registerSubAgent("admin", "管理员")
                .systemPrompt("你是子代理")
                .llm(childLlm)
                .toolRegistry(childTools)
                .build();

        FakeRunLlm parentLlm = new FakeRunLlm(
                // 幻觉调用发现阶段被拒的 admin
                FakeRunLlm.toolCalls(new ToolCall("c1", "admin", "{\"task\":\"do admin\"}")),
                // 后台 spawn 触发动态撤销
                FakeRunLlm.toolCalls(new ToolCall("c2", "writer",
                        "{\"task\":\"bg\",\"run_in_background\":true}")),
                // 前台委派允许
                FakeRunLlm.toolCalls(new ToolCall("c3", "writer", "{\"task\":\"fg\"}")),
                new ChatResult("final", null));
        List<AgentEvent> events = new ArrayList<>();
        ToolAuthorizationPolicy policy = req -> {
            if ("admin".equals(req.targetName()) || "admin".equals(req.toolName())) {
                return ToolAuthorizationDecision.deny(null, null);
            }
            if (!req.discovery() && req.arguments() != null && req.arguments().contains("run_in_background")) {
                return ToolAuthorizationDecision.deny(null, null);
            }
            return ToolAuthorizationDecision.allow();
        };
        Agent agent = Agent.builder(parentLlm, parentTools).build();

        agent.runWithContext(context("user-A", "shared-session", policy), "hi", events::add);

        assertFalse(argumentNames(parentLlm.capturedTools().get(0)).contains("admin"));
        assertTrue(argumentNames(parentLlm.capturedTools().get(0)).contains("writer"));
        assertEquals(0, childCalls.get());

        int deniedCount = 0;
        int subAgentSpawned = 0;
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.ToolDenied) deniedCount++;
            if (e instanceof AgentEvent.SubAgentSpawned) subAgentSpawned++;
        }
        assertEquals(2, deniedCount);
        assertEquals(0, subAgentSpawned);
    }

    @Test
    public void delegateModeRestrictsEnumAndRejectsDisallowedOrUnknownTargets() {
        AtomicInteger childCalls = new AtomicInteger();
        FakeRunLlm childLlm = new FakeRunLlm(new ChatResult("child", null));
        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("alpha", "允许")
                .systemPrompt("你是子代理")
                .llm(childLlm)
                .addBeforeToolCall(c -> {
                    childCalls.incrementAndGet();
                    return BeforeResult.pass();
                }).build();
        registry.registerSubAgent("beta", "禁止")
                .systemPrompt("你是子代理")
                .llm(childLlm)
                .addBeforeToolCall(c -> {
                    childCalls.incrementAndGet();
                    return BeforeResult.pass();
                }).build();

        FakeRunLlm parentLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(
                        new ToolCall("c1", ToolRegistry.DELEGATE_TOOL_NAME,
                                "{\"agentName\":\"beta\",\"task\":\"x\"}"),
                        new ToolCall("c2", ToolRegistry.DELEGATE_TOOL_NAME,
                                "{\"agentName\":\"unknown\",\"task\":\"y\"}")),
                new ChatResult("final", null));
        List<AgentEvent> events = new ArrayList<>();
        ToolAuthorizationPolicy policy = req -> {
            if (req.discovery()) {
                if ("beta".equals(req.targetName())) return ToolAuthorizationDecision.deny(null, null);
                return ToolAuthorizationDecision.allow();
            }
            if ("alpha".equals(req.targetName())) return ToolAuthorizationDecision.allow();
            return ToolAuthorizationDecision.deny(null, null);
        };
        Agent agent = Agent.builder(parentLlm, registry)
                .subAgentExposureMode(SubAgentExposureMode.DELEGATE).build();

        agent.runWithContext(context("user-A", "shared-session", policy), "hi", events::add);

        String enumSchema = parentLlm.capturedTools().get(0).get(0)
                .toFunctionDefinition().parameters().orElseThrow(AssertionError::new)
                ._additionalProperties().toString();
        assertTrue(enumSchema.contains("alpha"));
        assertFalse(enumSchema.contains("beta"));
        assertEquals(0, childCalls.get());
        List<String> codes = new ArrayList<>();
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.ToolDenied) codes.add(((AgentEvent.ToolDenied) e).publicCode());
        }
        assertEquals(java.util.Arrays.asList(
                ToolAuthorizationException.CODE_TARGET_NOT_ALLOWED,
                ToolAuthorizationException.CODE_TARGET_NOT_FOUND), codes);
    }

    @Test
    public void controlToolsCheckOwnRunRecordsAndDynamicTargetRevocation() {
        AtomicBoolean allowWorker = new AtomicBoolean(true);
        FakeRunLlm childLlm = new FakeRunLlm(new ChatResult("bg-result", null));
        ToolRegistry parentRegistry = new ToolRegistry();
        parentRegistry.registerSubAgent("worker", "后台")
                .systemPrompt("你是子代理")
                .llm(childLlm)
                .addBeforeToolCall(c -> BeforeResult.pass()).build();

        FakeRunLlm firstLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "worker",
                        "{\"task\":\"bg\",\"run_in_background\":true}")),
                FakeRunLlm.toolCalls(new ToolCall("c2", ToolRegistry.GET_RESULT_TOOL_NAME,
                        "{\"subagent_id\":\"forged-id\"}")),
                new ChatResult("final-1", null));
        List<AgentEvent> firstEvents = new ArrayList<>();
        ToolAuthorizationPolicy policy = req -> allowWorker.get() ? ToolAuthorizationDecision.allow()
                : ToolAuthorizationDecision.deny(null, null);
        Agent firstAgent = Agent.builder(firstLlm, parentRegistry).awaitTimeoutMs(1000).build();
        firstAgent.runWithContext(context("user-A", "shared-session", policy), "hi", firstEvents::add);

        String ownId = null;
        for (AgentEvent e : firstEvents) {
            if (e instanceof AgentEvent.SubAgentSpawned) ownId = ((AgentEvent.SubAgentSpawned) e).subAgentId();
        }
        assertNotNull(ownId);

        // 另一 run 使用伪造/跨 run 的 id 必须拒绝
        FakeRunLlm foreignLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", ToolRegistry.GET_RESULT_TOOL_NAME,
                        "{\"subagent_id\":\"" + ownId + "\"}")),
                FakeRunLlm.toolCalls(new ToolCall("c2", ToolRegistry.STEER_TOOL_NAME,
                        "{\"subagent_id\":\"" + ownId + "\",\"message\":\"hi\"}")),
                new ChatResult("final-foreign", null));
        List<AgentEvent> foreignEvents = new ArrayList<>();
        Agent.builder(foreignLlm, parentRegistry).build()
                .runWithContext(context("user-B", "shared-session", ToolAuthorizationPolicy.allowAll()),
                        "hi", foreignEvents::add);
        int notFound = 0;
        for (AgentEvent e : foreignEvents) {
            if (e instanceof AgentEvent.ToolDenied
                    && ToolAuthorizationException.CODE_TARGET_NOT_FOUND.equals(((AgentEvent.ToolDenied) e).publicCode())) {
                notFound++;
            }
        }
        assertEquals(2, notFound);

        // 目标被动态撤销后，即便记录属于本次 run 也拒绝 get/steer，零消费/零转向
        allowWorker.set(false);
        FakeRunLlm revokedLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "worker",
                        "{\"task\":\"bg\",\"run_in_background\":true}")),
                new ChatResult("final-revoked", null));
        List<AgentEvent> revokedEvents = new ArrayList<>();
        Agent.builder(revokedLlm, parentRegistry).build()
                .runWithContext(context("user-A", "shared-session", policy), "hi", revokedEvents::add);
        for (AgentEvent e : revokedEvents) {
            assertFalse(e instanceof AgentEvent.SubAgentSpawned);
        }
    }

    @Test
    public void childPolicyOnlyNarrowsAndInheritsIdentityAndResources() {
        AtomicInteger escalatedCalls = new AtomicInteger();
        AtomicInteger childToolCalls = new AtomicInteger();
        ToolRegistry childRegistry = new ToolRegistry();
        childRegistry.register("escalated_tool", "越权工具").handle(args -> {
            escalatedCalls.incrementAndGet();
            return "ESCALATED";
        });
        childRegistry.register("child_tool", "子代理工具").handle(args -> {
            childToolCalls.incrementAndGet();
            return args.runContext().require(RESOURCE) + ":" + args.runContext().identity().userId();
        });
        FakeRunLlm childLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("e1", "escalated_tool", "{}")),
                FakeRunLlm.toolCalls(new ToolCall("e2", "child_tool", "{}")),
                new ChatResult("child-done", null));
        ToolRegistry parentRegistry = new ToolRegistry();
        parentRegistry.registerSubAgent("kid", "子代理")
                .systemPrompt("你是子代理")
                .llm(childLlm)
                .toolRegistry(childRegistry)
                .authorizationPolicy(req -> "child_tool".equals(req.toolName())
                        ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null))
                .addBeforeToolCall(c -> BeforeResult.pass()) // 不能提权
                .build();
        FakeRunLlm parentLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "kid", "{\"task\":\"do\"}")),
                new ChatResult("parent-done", null));

        ToolAuthorizationPolicy parentPolicy = req -> {
            if ("kid".equals(req.toolName()) || "kid".equals(req.targetName())) return ToolAuthorizationDecision.allow();
            return "child_tool".equals(req.toolName()) || "escalated_tool".equals(req.toolName())
                    ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null);
        };
        List<AgentEvent> events = new ArrayList<>();
        Agent.builder(parentLlm, parentRegistry).build()
                .runWithContext(context("user-A", "shared-session", parentPolicy), "hi", events::add);

        assertEquals(0, escalatedCalls.get());
        assertEquals(1, childToolCalls.get());
        String childToolResult = null;
        for (Message m : childLlm.capturedMessages().get(2)) {
            if ("tool".equals(m.role()) && "e2".equals(m.toolCallId())) childToolResult = m.content();
        }
        assertEquals("HANDLE_A:user-A", childToolResult);
    }

    @Test
    public void abSameSessionNameConcurrentIsolationAndTracePropagation() throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(4);
        InMemoryTraceStore store = new InMemoryTraceStore();
        try {
            String outputA = runIsolated("user-A", "shared-session", pool, store);
            String outputB = runIsolated("user-B", "shared-session", pool, store);
            assertTrue(outputA.contains("HANDLE_A"));
            assertFalse(outputA.contains("HANDLE_B"));
            assertTrue(outputB.contains("HANDLE_B"));
            assertFalse(outputB.contains("HANDLE_A"));
            assertNull(ChainTrace.get());
        } finally {
            pool.shutdownNow();
        }
    }

    private String runIsolated(String user, String session, ExecutorService pool,
                               InMemoryTraceStore store) throws Exception {
        CopyOnWriteArrayList<String> seen = new CopyOnWriteArrayList<>();
        ToolRegistry childRegistry = new ToolRegistry();
        childRegistry.register("bg_retrieve", "后台检索").handle(args -> {
            seen.add("bg:" + args.runContext().require(RESOURCE) + ":" + ChainTrace.get());
            return args.runContext().identity().userId();
        });
        FakeRunLlm childLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("bg1", "bg_retrieve", "{}")),
                new ChatResult("child-ok", null));
        ToolRegistry parentRegistry = new ToolRegistry();
        parentRegistry.register("retrieve", "检索").handle(args -> {
            String trace = ChainTrace.get();
            seen.add("fg:" + args.runContext().require(RESOURCE) + ":" + trace);
            return args.runContext().identity().userId();
        });
        parentRegistry.registerSubAgent("researcher", "调研")
                .systemPrompt("你是子代理")
                .llm(childLlm).toolRegistry(childRegistry).build();

        FakeRunLlm parentLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(
                        new ToolCall("p1", "retrieve", "{}"),
                        new ToolCall("p2", "retrieve", "{}"),
                        new ToolCall("p3", "researcher",
                                "{\"task\":\"bg\",\"run_in_background\":true}")),
                new ChatResult("parent-ok", null));
        Agent agent = Agent.builder(parentLlm, parentRegistry)
                .executor(pool).trace(store).awaitTimeoutMs(2000).build();
        List<AgentEvent> events = Collections.synchronizedList(new ArrayList<>());
        ChatResult result = agent.runWithContext(context(user, session, ToolAuthorizationPolicy.allowAll()),
                "hi", events::add);
        String ownHandle = user.equals("user-A") ? "HANDLE_A" : "HANDLE_B";
        for (String s : seen) {
            assertTrue("串行化污染: " + s, s.contains(ownHandle));
            assertNotEquals("null", s.substring(s.lastIndexOf(':') + 1));
        }
        Trace trace = store.getTrace(result.runtimeId()).orElseThrow(AssertionError::new);
        assertFalse(traceDump(trace).contains(ownHandle));
        return String.join("|", seen);
    }

    @Test
    public void abTrulyConcurrentRunsWithBarrierDoNotCrossHandles() throws Exception {
        ExecutorService callers = Executors.newFixedThreadPool(2);
        ExecutorService workers = Executors.newFixedThreadPool(8);
        try {
            java.util.concurrent.CyclicBarrier barrier = new java.util.concurrent.CyclicBarrier(2);
            List<String> handleA = java.util.Collections.synchronizedList(new ArrayList<>());
            List<String> handleB = java.util.Collections.synchronizedList(new ArrayList<>());

            ToolRegistry registry = new ToolRegistry();
            registry.register("sync_tool", "并发同步工具").handle(args -> {
                String value = args.runContext().require(RESOURCE);
                try {
                    barrier.await(5, java.util.concurrent.TimeUnit.SECONDS);
                } catch (Exception e) {
                    throw new RuntimeException("barrier failed", e);
                }
                // 两次并行调用，扩大重叠窗口
                String value2 = args.runContext().require(RESOURCE);
                if (!value.equals(value2)) return "RACE";
                if (value.endsWith("A")) handleA.add(value);
                else handleB.add(value);
                return value;
            });

            Future<String> fa = callers.submit(() -> {
                FakeRunLlm llm = new FakeRunLlm(
                        FakeRunLlm.toolCalls(new ToolCall("a1", "sync_tool", "{}"),
                                new ToolCall("a2", "sync_tool", "{}")),
                        new ChatResult("done-A", null));
                return Agent.builder(llm, registry).executor(workers).build()
                        .runWithContext(context("user-A", "same-session", ToolAuthorizationPolicy.allowAll()), "go").content();
            });
            Future<String> fb = callers.submit(() -> {
                FakeRunLlm llm = new FakeRunLlm(
                        FakeRunLlm.toolCalls(new ToolCall("b1", "sync_tool", "{}"),
                                new ToolCall("b2", "sync_tool", "{}")),
                        new ChatResult("done-B", null));
                return Agent.builder(llm, registry).executor(workers).build()
                        .runWithContext(context("user-B", "same-session", ToolAuthorizationPolicy.allowAll()), "go").content();
            });
            assertEquals("done-A", fa.get(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals("done-B", fb.get(10, java.util.concurrent.TimeUnit.SECONDS));
            assertEquals(2, handleA.size());
            assertEquals(2, handleB.size());
            assertFalse(handleA.contains("HANDLE_B"));
            assertFalse(handleB.contains("HANDLE_A"));
        } finally {
            callers.shutdownNow();
            workers.shutdownNow();
        }
    }

    @Test
    public void delegateCandidateDiscoveryCarriesExposedToolNameAndTargetName() {
        FakeRunLlm childLlm = new FakeRunLlm(new ChatResult("child-alpha", null));
        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("alpha", "A").systemPrompt("a").llm(childLlm).build();
        registry.registerSubAgent("beta", "B").systemPrompt("b").llm(childLlm).build();

        FakeRunLlm parentLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", ToolRegistry.DELEGATE_TOOL_NAME,
                        "{\"agentName\":\"alpha\",\"task\":\"hi\"}")),
                new ChatResult("done", null));
        ToolAuthorizationPolicy policy = req -> {
            if (req.discovery()) {
                if (req.targetName() != null) {
                    // 带 targetName 的发现：toolName 为暴露工具（DELEGATE 容器或控制工具），targetName 为具体子代理
                    assertTrue("意外工具名: " + req.toolName(),
                            ToolRegistry.DELEGATE_TOOL_NAME.equals(req.toolName())
                                    || ToolRegistry.GET_RESULT_TOOL_NAME.equals(req.toolName())
                                    || ToolRegistry.STEER_TOOL_NAME.equals(req.toolName()));
                    return "alpha".equals(req.targetName())
                            ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null);
                }
                return ToolAuthorizationDecision.allow();
            }
            if (ToolRegistry.DELEGATE_TOOL_NAME.equals(req.toolName())) {
                return "alpha".equals(req.targetName())
                        ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null);
            }
            return ToolAuthorizationDecision.allow();
        };
        String result = Agent.builder(parentLlm, registry)
                .subAgentExposureMode(SubAgentExposureMode.DELEGATE).build()
                .runWithContext(context("user-A", "shared-session", policy), "go").content();
        assertEquals("done", result);
        assertFalse(TestText.messages(parentLlm.capturedMessages().get(1)).contains("TOOL_DENIED"));
    }

    @Test
    public void delegatePureToolNameTargetPolicyAllowsAllowedTarget() {
        FakeRunLlm childLlm = new FakeRunLlm(new ChatResult("child-alpha", null));
        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("alpha", "A").systemPrompt("a").llm(childLlm).build();
        registry.registerSubAgent("beta", "B").systemPrompt("b").llm(childLlm).build();

        FakeRunLlm parentLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", ToolRegistry.DELEGATE_TOOL_NAME,
                        "{\"agentName\":\"alpha\",\"task\":\"hi\"}")),
                FakeRunLlm.toolCalls(new ToolCall("c2", ToolRegistry.DELEGATE_TOOL_NAME,
                        "{\"agentName\":\"beta\",\"task\":\"no\"}")),
                FakeRunLlm.toolCalls(new ToolCall("c3", ToolRegistry.DELEGATE_TOOL_NAME,
                        "{\"agentName\":\"unknown\",\"task\":\"no\"}")),
                new ChatResult("done", null));
        ToolAuthorizationPolicy pureTargetPolicy = req ->
                "delegate_to_subagent".equals(req.toolName()) && "alpha".equals(req.targetName())
                        ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null);
        List<AgentEvent> events = new ArrayList<>();
        String result = Agent.builder(parentLlm, registry)
                .subAgentExposureMode(SubAgentExposureMode.DELEGATE).build()
                .runWithContext(context("user-A", "shared-session", pureTargetPolicy), "go", events::add)
                .content();

        assertEquals("done", result);
        String enumSchema = parentLlm.capturedTools().get(0).get(0)
                .toFunctionDefinition().parameters().orElseThrow(AssertionError::new)
                ._additionalProperties().toString();
        assertTrue(enumSchema.contains("alpha"));
        assertFalse(enumSchema.contains("beta"));
        List<String> codes = new ArrayList<>();
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.ToolDenied) codes.add(((AgentEvent.ToolDenied) e).publicCode());
        }
        assertEquals(java.util.Arrays.asList(
                ToolAuthorizationException.CODE_TARGET_NOT_ALLOWED,
                ToolAuthorizationException.CODE_TARGET_NOT_FOUND), codes);
    }

    @Test
    public void spawnRevocationBeforeDispatchCreatesNoRecordOrEvents() {
        AtomicBoolean allow = new AtomicBoolean(true);
        FakeRunLlm childLlm = new FakeRunLlm(new ChatResult("child", null));
        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("worker", "后台").systemPrompt("w").llm(childLlm).build();
        FakeRunLlm parentLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "worker",
                        "{\"task\":\"bg\",\"run_in_background\":true}")),
                new ChatResult("done", null));
        List<AgentEvent> events = new ArrayList<>();
        Agent.builder(parentLlm, registry)
                .callback(new com.non.chain.callback.ChainCallback() {
                    @Override
                    public void onToolStart(com.non.chain.callback.event.ToolStartEvent e) {
                        allow.set(false);
                    }
                })
                .build().runWithContext(
                        context("user-A", "shared-session", req -> allow.get()
                                ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null)),
                        "go", events::add);
        for (AgentEvent e : events) {
            assertFalse(e instanceof AgentEvent.SubAgentSpawned);
            assertFalse(e instanceof AgentEvent.SubAgentStarted);
        }
        assertTrue(events.stream().anyMatch(e -> e instanceof AgentEvent.ToolDenied));
    }

    @Test
    public void revocationAfterSpawnAtWorkerGateProducesFixedDenialWithoutStart() {
        AtomicBoolean allow = new AtomicBoolean(true);
        AtomicInteger childLlmCalls = new AtomicInteger();
        FakeRunLlm childLlm = new FakeRunLlm(new ChatResult("child-out", null));
        ScriptCountingChildLlm countingLlm = new ScriptCountingChildLlm(childLlm, childLlmCalls);
        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("worker", "后台").systemPrompt("w").llm(countingLlm).build();
        FakeRunLlm parentLlm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "worker",
                        "{\"task\":\"bg\",\"run_in_background\":true}")),
                new ChatResult("done", null));
        List<AgentEvent> events = new ArrayList<>();
        AtomicReference<String> spawnedId = new AtomicReference<>();
        Agent.builder(parentLlm, registry).build().runWithContext(
                context("user-A", "shared-session", req -> allow.get()
                        ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null)),
                "go", e -> {
                    events.add(e);
                    if (e instanceof AgentEvent.SubAgentSpawned) {
                        spawnedId.set(((AgentEvent.SubAgentSpawned) e).subAgentId());
                        allow.set(false);
                    }
                });
        assertNotNull(spawnedId.get());
        boolean sawStarted = false, sawCompleted = false, sawDenied = false;
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.SubAgentStarted
                    && spawnedId.get().equals(((AgentEvent.SubAgentStarted) e).subAgentId())) sawStarted = true;
            if (e instanceof AgentEvent.SubAgentCompleted
                    && spawnedId.get().equals(((AgentEvent.SubAgentCompleted) e).subAgentId())) sawCompleted = true;
            if (e instanceof AgentEvent.ToolDenied) sawDenied = true;
        }
        assertTrue(sawDenied);
        assertFalse(sawStarted);
        assertFalse(sawCompleted);
        assertEquals(0, childLlmCalls.get());
        assertFalse(TestText.allMessages(parentLlm.capturedMessages()).contains("child-out"));
    }

    private static final class ScriptCountingChildLlm implements com.non.chain.provider.LLM {
        private final com.non.chain.provider.LLM delegate;
        private final AtomicInteger calls;
        ScriptCountingChildLlm(com.non.chain.provider.LLM d, AtomicInteger c) { this.delegate = d; this.calls = c; }
        @Override public boolean supportsMultipleSystemMessages() { return delegate.supportsMultipleSystemMessages(); }
        @Override public java.util.List<Message> prepareMessages(java.util.List<Message> m) { return delegate.prepareMessages(m); }
        @Override public long contextWindow() { return delegate.contextWindow(); }
        @Override public com.non.chain.ChatResult chat(String s, String u, com.non.chain.OutputFormat f) { calls.incrementAndGet(); return delegate.chat(s, u, f); }
        @Override public com.non.chain.ChatResult chat(java.util.List<Message> m, com.non.chain.OutputFormat f) { calls.incrementAndGet(); return delegate.chat(m, f); }
        @Override public com.non.chain.ChatResult chat(String s, String u, java.util.List<com.non.chain.tool.Tool> t, com.non.chain.OutputFormat f) { calls.incrementAndGet(); return delegate.chat(s, u, t, f); }
        @Override public com.non.chain.ChatResult chat(java.util.List<Message> m, java.util.List<com.non.chain.tool.Tool> t, com.non.chain.OutputFormat f) { calls.incrementAndGet(); return delegate.chat(m, t, f); }
        @Override public com.non.chain.ChatResult streamChat(String s, String u, com.non.chain.OutputFormat f, java.util.function.Consumer<com.non.chain.ChatChunk> c) { calls.incrementAndGet(); return delegate.streamChat(s, u, f, c); }
        @Override public com.non.chain.ChatResult streamChat(java.util.List<Message> m, com.non.chain.OutputFormat f, java.util.function.Consumer<com.non.chain.ChatChunk> c) { calls.incrementAndGet(); return delegate.streamChat(m, f, c); }
        @Override public com.non.chain.ChatResult streamChat(String s, String u, java.util.List<com.non.chain.tool.Tool> t, com.non.chain.OutputFormat f, java.util.function.Consumer<com.non.chain.ChatChunk> c) { calls.incrementAndGet(); return delegate.streamChat(s, u, t, f, c); }
        @Override public com.non.chain.ChatResult streamChat(java.util.List<Message> m, java.util.List<com.non.chain.tool.Tool> t, com.non.chain.OutputFormat f, java.util.function.Consumer<com.non.chain.ChatChunk> c) { calls.incrementAndGet(); return delegate.streamChat(m, t, f, c); }
    }

    private static String traceDump(Trace trace) {
        StringBuilder sb = new StringBuilder();
        for (com.non.chain.trace.Span span : trace.spans()) {
            sb.append(span.name()).append(span.error()).append(' ')
                    .append(TraceSerializer.serializeAttributes(span.attributes()));
        }
        return sb.toString();
    }
}
