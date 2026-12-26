package com.non.chain.agent;

import com.non.chain.ChatChunk;
import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.OutputFormat;
import com.non.chain.provider.LLM;
import com.non.chain.tool.Tool;
import com.non.chain.tool.ToolCall;
import com.non.chain.tool.ToolRegistry;
import com.non.chain.trace.InMemoryTraceStore;
import com.non.chain.trace.Span;
import com.non.chain.trace.TraceSerializer;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BiConsumer;
import java.util.function.Function;

import static org.junit.Assert.*;

public class AgentAuthorizationBoundaryTest {

    private static final String SECRET = "PRIVATE_DIAG_77zz";
    private static final String HANDLE_SECRET = "HANDLE_SECRET_ab12";
    private static final String PRIVATE_TOOL_OUTPUT = "PRIVATE_CHILD_OUTPUT_77ee";
    private static final RunContextKey<String> RESOURCE = RunContextKey.of("resource", String.class);

    /** 脚本化 fake 模型：按调用序号动态产出响应，支持执行前钩子与同步/流式捕获。 */
    private static final class ScriptLlm implements LLM {
        private final Function<Integer, ChatResult> script;
        private final BiConsumer<Integer, List<Message>> beforeReply;
        private final List<List<Message>> messages = Collections.synchronizedList(new ArrayList<>());
        private final List<List<Tool>> tools = Collections.synchronizedList(new ArrayList<>());
        private final AtomicInteger calls = new AtomicInteger();

        ScriptLlm(Function<Integer, ChatResult> script) {
            this(script, null);
        }

        ScriptLlm(Function<Integer, ChatResult> script, BiConsumer<Integer, List<Message>> beforeReply) {
            this.script = script;
            this.beforeReply = beforeReply;
        }

        private ChatResult next(List<Message> m, List<Tool> t) {
            messages.add(new ArrayList<>(m));
            tools.add(t == null ? Collections.emptyList() : new ArrayList<>(t));
            int idx = calls.getAndIncrement();
            if (beforeReply != null) beforeReply.accept(idx, messages.get(idx));
            return script.apply(idx);
        }

        List<Tool> firstRoundTools() { return tools.get(0); }
        int callCount() { return calls.get(); }

        @Override public boolean supportsMultipleSystemMessages() { return true; }
        @Override public long contextWindow() { return -1; }
        @Override public ChatResult chat(String s, String u, OutputFormat f) { throw new UnsupportedOperationException(); }
        @Override public ChatResult chat(List<Message> m, OutputFormat f) { return next(m, Collections.emptyList()); }
        @Override public ChatResult chat(String s, String u, List<Tool> t, OutputFormat f) { throw new UnsupportedOperationException(); }
        @Override public ChatResult chat(List<Message> m, List<Tool> t, OutputFormat f) { return next(m, t); }
        @Override public ChatResult streamChat(String s, String u, OutputFormat f, java.util.function.Consumer<ChatChunk> c) { throw new UnsupportedOperationException(); }
        @Override public ChatResult streamChat(List<Message> m, OutputFormat f, java.util.function.Consumer<ChatChunk> c) { return next(m, Collections.emptyList()); }
        @Override public ChatResult streamChat(String s, String u, List<Tool> t, OutputFormat f, java.util.function.Consumer<ChatChunk> c) { throw new UnsupportedOperationException(); }
        @Override public ChatResult streamChat(List<Message> m, List<Tool> t, OutputFormat f, java.util.function.Consumer<ChatChunk> c) { return next(m, t); }
    }

    private static AgentRunContext context(ToolAuthorizationPolicy policy) {
        return AgentRunContext.builder()
                .identity(AgentRunContext.RunIdentity.builder().userId("user-A").sessionId("shared").build())
                .policy(policy)
                .put(RESOURCE, HANDLE_SECRET)
                .build();
    }

    private static String toolResultOf(List<Message> messages, String toolCallId) {
        for (Message m : messages) {
            if ("tool".equals(m.role()) && toolCallId.equals(m.toolCallId())) return m.content();
        }
        return null;
    }

    @Test
    public void controlToolsFilterPerToolAndTargetAndRejectHallucinations() {
        ScriptLlm childLlm = new ScriptLlm(i -> new ChatResult("child-ok", null));
        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("workerA", "A").systemPrompt("a").llm(childLlm).build();
        registry.registerSubAgent("workerB", "B").systemPrompt("b").llm(childLlm).build();

        AtomicReference<String> idA = new AtomicReference<>();
        AtomicReference<String> idB = new AtomicReference<>();

        Function<Integer, ChatResult> script = i -> {
            switch (i) {
                case 0:
                    return FakeRunLlm.toolCalls(
                            new ToolCall("sA", "workerA", "{\"task\":\"taskA\",\"run_in_background\":true}"),
                            new ToolCall("sB", "workerB", "{\"task\":\"taskB\",\"run_in_background\":true}"));
                case 1:
                    return FakeRunLlm.toolCalls(new ToolCall("gB", ToolRegistry.GET_RESULT_TOOL_NAME,
                            "{\"subagent_id\":\"" + idB.get() + "\",\"wait\":true}"));
                case 2:
                    return FakeRunLlm.toolCalls(new ToolCall("stA", ToolRegistry.STEER_TOOL_NAME,
                            "{\"subagent_id\":\"" + idA.get() + "\",\"message\":\"x\"}"));
                case 3:
                    return FakeRunLlm.toolCalls(new ToolCall("gA", ToolRegistry.GET_RESULT_TOOL_NAME,
                            "{\"subagent_id\":\"" + idA.get() + "\",\"wait\":true}"));
                default:
                    return new ChatResult("done", null);
            }
        };
        ScriptLlm parentLlm = new ScriptLlm(script);
        ToolAuthorizationPolicy policy = req -> {
            if (ToolRegistry.STEER_TOOL_NAME.equals(req.toolName())) {
                return ToolAuthorizationDecision.deny(null, null);
            }
            if (ToolRegistry.GET_RESULT_TOOL_NAME.equals(req.toolName())) {
                return "workerA".equals(req.targetName())
                        ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null);
            }
            return ToolAuthorizationDecision.allow();
        };

        Agent.builder(parentLlm, registry).awaitTimeoutMs(2000).build()
                .runWithContext(context(policy), "go", e -> {
                    if (e instanceof AgentEvent.SubAgentSpawned) {
                        AgentEvent.SubAgentSpawned s = (AgentEvent.SubAgentSpawned) e;
                        if ("taskA".equals(s.task())) idA.set(s.subAgentId());
                        if ("taskB".equals(s.task())) idB.set(s.subAgentId());
                    }
                });

        List<String> exposed = new ArrayList<>();
        for (Tool t : parentLlm.firstRoundTools()) exposed.add(t.name());
        assertFalse(exposed.contains(ToolRegistry.STEER_TOOL_NAME));
        assertTrue(exposed.contains(ToolRegistry.GET_RESULT_TOOL_NAME));

        assertEquals(ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_TARGET_NOT_ALLOWED),
                toolResultOf(parentLlm.messages.get(2), "gB"));
        assertEquals(ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_NOT_AVAILABLE),
                toolResultOf(parentLlm.messages.get(3), "stA"));
        assertFalse(toolResultOf(parentLlm.messages.get(4), "gA").startsWith("[TOOL_DENIED]"));
    }

    @Test
    public void queuedSpawnRevokedBeforeWorkerStartsRunsNoChildLlmOrTool() {
        CountDownLatch releaseBlocker = new CountDownLatch(1);
        ScriptLlm blockerLlm = new ScriptLlm(i -> {
            try { releaseBlocker.await(3, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return new ChatResult("blocker-done", null);
        });
        AtomicInteger queuedHandlerCalls = new AtomicInteger();
        AtomicInteger queuedLlmCalls = new AtomicInteger();
        ScriptLlm queuedLlm = new ScriptLlm(i -> {
            queuedLlmCalls.incrementAndGet();
            return i == 0
                    ? FakeRunLlm.toolCalls(new ToolCall("q1", "side_effect_tool", "{}"))
                    : new ChatResult("should-not-run", null);
        });
        ToolRegistry childTools = new ToolRegistry();
        childTools.register("side_effect_tool", "副作用").handle(args -> {
            queuedHandlerCalls.incrementAndGet();
            return "SIDE_EFFECT";
        });
        ToolRegistry parentRegistry = new ToolRegistry();
        parentRegistry.registerSubAgent("blocker", "阻塞").systemPrompt("b")
                .llm(blockerLlm).maxIterations(1).build();
        parentRegistry.registerSubAgent("queued", "排队").systemPrompt("q")
                .llm(queuedLlm).toolRegistry(childTools).maxIterations(2).build();

        ScriptLlm parentLlm = new ScriptLlm(i -> {
            if (i == 0) return FakeRunLlm.toolCalls(new ToolCall("b1", "blocker",
                    "{\"task\":\"block\",\"run_in_background\":true}"));
            if (i == 1) return FakeRunLlm.toolCalls(new ToolCall("q0", "queued",
                    "{\"task\":\"queued-task\",\"run_in_background\":true}"));
            return new ChatResult("parent-done", null);
        });
        AtomicBoolean allowQueued = new AtomicBoolean(true);
        AtomicReference<String> queuedRecordId = new AtomicReference<>();
        List<AgentEvent> events = Collections.synchronizedList(new ArrayList<>());

        Agent.builder(parentLlm, parentRegistry).maxBackgroundRunning(1).awaitTimeoutMs(3000)
                .executor(null) // 父串行，确保 ToolEnd 一定在 pending.addLast 之后触发
                .build()
                .runWithContext(
                        context(req -> "queued".equals(req.targetName()) && !allowQueued.get()
                                ? ToolAuthorizationDecision.deny(null, null) : ToolAuthorizationDecision.allow()),
                        "go", e -> {
                            events.add(e);
                            if (e instanceof AgentEvent.SubAgentSpawned && "queued".equals(((AgentEvent.SubAgentSpawned) e).name())) {
                                queuedRecordId.set(((AgentEvent.SubAgentSpawned) e).subAgentId());
                            }
                            if (e instanceof AgentEvent.ToolEnd
                                    && "queued".equals(((AgentEvent.ToolEnd) e).toolName())) {
                                // ToolEnd 表示 spawnScoped 已返回（已入 pending 队列）；此后撤销并放行 blocker
                                allowQueued.set(false);
                                releaseBlocker.countDown();
                            }
                        });

        assertNotNull(queuedRecordId.get());
        boolean sawSpawned = false, sawStarted = false, sawCompleted = false, sawDenied = false;
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.SubAgentSpawned && queuedRecordId.get().equals(((AgentEvent.SubAgentSpawned) e).subAgentId())) sawSpawned = true;
            if (e instanceof AgentEvent.SubAgentStarted && queuedRecordId.get().equals(((AgentEvent.SubAgentStarted) e).subAgentId())) sawStarted = true;
            if (e instanceof AgentEvent.SubAgentCompleted && queuedRecordId.get().equals(((AgentEvent.SubAgentCompleted) e).subAgentId())) sawCompleted = true;
            if (e instanceof AgentEvent.ToolDenied && "queued".equals(((AgentEvent.ToolDenied) e).toolName())) sawDenied = true;
        }
        assertTrue(sawSpawned);   // 合法入队通知不回滚
        assertFalse(sawStarted);  // 撤销后绝不伪发 started/completed
        assertFalse(sawCompleted);
        assertTrue(sawDenied);
        assertEquals(0, queuedLlmCalls.get());
        assertEquals(0, queuedHandlerCalls.get());
    }

    @Test
    public void foregroundAndSteerRevocationInsideBeforeInterceptorHasZeroAction() throws Exception {
        CountDownLatch childBlock = new CountDownLatch(1);
        ScriptLlm bgChildLlm = new ScriptLlm(i -> {
            try { childBlock.await(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return new ChatResult("bg-done", null);
        });
        AtomicInteger fgChildCalls = new AtomicInteger();
        ScriptLlm fgChildLlm = new ScriptLlm(i -> {
            fgChildCalls.incrementAndGet();
            return new ChatResult("fg-should-not-run", null);
        });
        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("kid", "前台子代理").systemPrompt("k").llm(fgChildLlm).build();
        registry.registerSubAgent("bg", "后台子代理").systemPrompt("b").llm(bgChildLlm).build();

        AtomicBoolean allowControl = new AtomicBoolean(true);
        AtomicBoolean allowFg = new AtomicBoolean(true);
        AtomicReference<String> bgRecordHolder = new AtomicReference<>();
        ScriptLlm parentLlm = new ScriptLlm(i -> {
            if (i == 0) return FakeRunLlm.toolCalls(new ToolCall("s1", "bg",
                    "{\"task\":\"sleep\",\"run_in_background\":true}"));
            if (i == 1) {
                String bgId = bgRecordHolder.get();
                return FakeRunLlm.toolCalls(
                        new ToolCall("st1", ToolRegistry.STEER_TOOL_NAME,
                                "{\"subagent_id\":\"" + bgId + "\",\"message\":\"inject\"}"),
                        new ToolCall("fg1", "kid", "{\"task\":\"go\"}"));
            }
            return new ChatResult("done", null);
        });
        List<AgentEvent> events = Collections.synchronizedList(new ArrayList<>());
        InMemoryTraceStore store = new InMemoryTraceStore();

        Agent agent = Agent.builder(parentLlm, registry).trace(store)
                .addBeforeToolCall(c -> {
                    if (ToolRegistry.STEER_TOOL_NAME.equals(c.toolName())) allowControl.set(false);
                    if ("kid".equals(c.toolName())) allowFg.set(false);
                    return BeforeResult.pass();
                })
                .build();

        ChatResult result = agent.runWithContext(
                context(req -> {
                    String target = req.targetName();
                    if ("bg".equals(target) && ToolRegistry.STEER_TOOL_NAME.equals(req.toolName()) && !allowControl.get()) {
                        return ToolAuthorizationDecision.deny(null, null);
                    }
                    if ("kid".equals(target) && !allowFg.get()) {
                        return ToolAuthorizationDecision.deny(null, null);
                    }
                    return ToolAuthorizationDecision.allow();
                }), "go", e -> {
                    events.add(e);
                    if (e instanceof AgentEvent.SubAgentSpawned) {
                        bgRecordHolder.set(((AgentEvent.SubAgentSpawned) e).subAgentId());
                    }
                });
        childBlock.countDown();

        assertEquals("done", result.content());
        assertEquals(0, fgChildCalls.get());
        for (AgentEvent e : events) {
            assertFalse(e instanceof AgentEvent.SubAgentSteered);
        }
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.ToolStart) {
                String n = ((AgentEvent.ToolStart) e).toolName();
                assertFalse(ToolRegistry.STEER_TOOL_NAME.equals(n) || "kid".equals(n));
            }
        }
        String steerResult = null, fgResult = null;
        for (Message m : parentLlm.messages.get(2)) {
            if ("tool".equals(m.role()) && "st1".equals(m.toolCallId())) steerResult = m.content();
            if ("tool".equals(m.role()) && "fg1".equals(m.toolCallId())) fgResult = m.content();
        }
        assertEquals(ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_DENIED), steerResult);
        assertEquals(ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_DENIED), fgResult);
    }

    @Test
    public void getResultWaitAndImplicitJoinRevocationNeverLeakOutput() {
        ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        AtomicReference<String> rootId = new AtomicReference<>();
        try {
            ScriptLlm slowChild = new ScriptLlm(i -> {
                try { Thread.sleep(350); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                return new ChatResult(PRIVATE_TOOL_OUTPUT, null);
            });
            ToolRegistry registry = new ToolRegistry();
            registry.registerSubAgent("worker", "后台").systemPrompt("w").llm(slowChild).build();

            AtomicBoolean allowResult = new AtomicBoolean(true);
            AtomicReference<String> idRef = new AtomicReference<>();
            ScriptLlm parentLlm = new ScriptLlm(i -> {
                if (i == 0) return FakeRunLlm.toolCalls(new ToolCall("s1", "worker",
                        "{\"task\":\"bg\",\"run_in_background\":true}"));
                if (i == 1) return FakeRunLlm.toolCalls(new ToolCall("g1", ToolRegistry.GET_RESULT_TOOL_NAME,
                        "{\"subagent_id\":\"" + idRef.get() + "\",\"wait\":true}"));
                return new ChatResult("done", null);
            });
            InMemoryTraceStore store = new InMemoryTraceStore();
            ToolAuthorizationPolicy policy = req -> {
                if (req.targetId() != null || ToolRegistry.GET_RESULT_TOOL_NAME.equals(req.toolName())) {
                    return allowResult.get() ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null);
                }
                if ("worker".equals(req.targetName()) && !req.discovery() && req.arguments() == null) {
                    return allowResult.get() ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null);
                }
                return ToolAuthorizationDecision.allow();
            };

            ChatResult result = Agent.builder(parentLlm, registry).trace(store).awaitTimeoutMs(2000).build()
                    .runWithContext(context(policy), "go", e -> {
                        if (e instanceof AgentEvent.SubAgentSpawned) {
                            idRef.set(((AgentEvent.SubAgentSpawned) e).subAgentId());
                            scheduler.schedule(() -> allowResult.set(false), 150, TimeUnit.MILLISECONDS);
                        }
                    });
            rootId.set(result.runtimeId());

            assertEquals(1, slowChild.callCount());
            assertEquals("done", result.content());
            for (List<Message> round : parentLlm.messages) {
                assertFalse(TestText.messages(round).contains(PRIVATE_TOOL_OUTPUT));
            }
            assertEquals(ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_DENIED),
                    toolResultOf(parentLlm.messages.get(2), "g1"));
            assertFalse(traceDump(store, rootId.get()).contains(PRIVATE_TOOL_OUTPUT));
            assertFalse(traceDump(store, rootId.get()).contains(HANDLE_SECRET));
        } finally {
            scheduler.shutdownNow();
        }
    }

    @Test(timeout = 6000)
    public void awaitAllTimeoutWithOnlyPendingDoesNotSpinAndCancelsUnstarted() throws Exception {
        CountDownLatch releaseA = new CountDownLatch(1);
        CountDownLatch aCompleted = new CountDownLatch(1);
        CountDownLatch bEntered = new CountDownLatch(1);
        AtomicInteger cCalls = new AtomicInteger();
        ScriptLlm aLlm = new ScriptLlm(i -> {
            try { releaseA.await(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return new ChatResult("A-result", null);
        });
        ScriptLlm bLlm = new ScriptLlm(i -> {
            bEntered.countDown();
            try { Thread.sleep(2500); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return new ChatResult("B-result", null);
        });
        ScriptLlm cLlm = new ScriptLlm(i -> {
            cCalls.incrementAndGet();
            return new ChatResult("C-result", null);
        });

        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("a", "A").systemPrompt("a").llm(aLlm).maxIterations(1).build();
        registry.registerSubAgent("b", "B").systemPrompt("b").llm(bLlm).maxIterations(1).build();
        registry.registerSubAgent("c", "C").systemPrompt("c").llm(cLlm).maxIterations(1).build();

        ScriptLlm parentLlm = new ScriptLlm(i -> {
            if (i == 0) {
                return FakeRunLlm.toolCalls(
                        new ToolCall("sa", "a", "{\"task\":\"A\",\"run_in_background\":true}"),
                        new ToolCall("sb", "b", "{\"task\":\"B\",\"run_in_background\":true}"),
                        new ToolCall("sc", "c", "{\"task\":\"C\",\"run_in_background\":true}"));
            }
            return new ChatResult("final-ok", null);
        }, (idx, msgs) -> {
            if (idx == 1) {
                // 首轮 spawn 已全部返回并排队：释 A 完成（未消费）、让 B 占住唯一 slot、C 留 pending
                releaseA.countDown();
                try {
                    assertTrue(aCompleted.await(2, TimeUnit.SECONDS));
                    assertTrue(bEntered.await(2, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });

        long start = System.currentTimeMillis();
        ChatResult result = Agent.builder(parentLlm, registry)
                .executor(null).maxBackgroundRunning(1).awaitTimeoutMs(1000)
                .build()
                .runWithContext(context(ToolAuthorizationPolicy.allowAll()), "go", e -> {
                    if (e instanceof AgentEvent.SubAgentCompleted && "a".equals(((AgentEvent.SubAgentCompleted) e).name())) {
                        aCompleted.countDown();
                    }
                });
        long elapsed = System.currentTimeMillis() - start;

        assertEquals("final-ok", result.content());
        assertTrue("awaitAll 不应超时自旋: elapsed=" + elapsed, elapsed < 4500);
        assertEquals(0, cCalls.get());
        boolean sawAInjected = false;
        for (Message m : parentLlm.messages.get(2)) {
            if (m.content() != null && m.content().contains("A-result")) sawAInjected = true;
        }
        assertTrue(sawAInjected);
    }

    private static final String SPAWN_ARGS = "{\"task\":\"bg\",\"run_in_background\":true}";
    private static final String CHILD_JOIN_SECRET = "CHILD_JOIN_SECRET_91ac";

    @Test
    public void implicitJoinRecheckUsesOriginalArgumentsAndCallId() throws Exception {
        CountDownLatch childEntered = new CountDownLatch(1);
        CountDownLatch releaseChild = new CountDownLatch(1);
        CountDownLatch childCompleted = new CountDownLatch(1);
        ScriptLlm childLlm = new ScriptLlm(i -> {
            childEntered.countDown();
            try { releaseChild.await(2, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return new ChatResult(CHILD_JOIN_SECRET, null);
        });
        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("worker", "后台").systemPrompt("w").llm(childLlm).build();

        AtomicBoolean revoked = new AtomicBoolean(false);
        AtomicInteger nullNonDiscovery = new AtomicInteger();
        AtomicInteger matchedDeny = new AtomicInteger();
        ToolAuthorizationPolicy policy = req -> {
            if (req.discovery()) return ToolAuthorizationDecision.allow();
            if ("worker".equals(req.targetName())) {
                if (req.arguments() == null || req.toolCallId() == null) {
                    // 假如实现丢失原始参数/调用 ID 会落到这里被放行（用于捕获回归）
                    nullNonDiscovery.incrementAndGet();
                    return ToolAuthorizationDecision.allow();
                }
                if (revoked.get() && SPAWN_ARGS.equals(req.arguments()) && "c-spawn".equals(req.toolCallId())) {
                    matchedDeny.incrementAndGet();
                    return ToolAuthorizationDecision.deny(null, null);
                }
            }
            return ToolAuthorizationDecision.allow();
        };
        ScriptLlm parentLlm = new ScriptLlm(i -> {
            if (i == 0) {
                return FakeRunLlm.toolCalls(new ToolCall("c-spawn", "worker", SPAWN_ARGS));
            }
            if (i == 1) return new ChatResult("done-1", null);
            return new ChatResult("done-2", null);
        }, (idx, msgs) -> {
            if (idx == 1) {
                try {
                    assertTrue(childEntered.await(2, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
                revoked.set(true);
                releaseChild.countDown();
                try {
                    assertTrue(childCompleted.await(2, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                }
            }
        });

        ChatResult result = Agent.builder(parentLlm, registry).awaitTimeoutMs(2000).build()
                .runWithContext(context(policy), "go", e -> {
                    if (e instanceof AgentEvent.SubAgentCompleted && "worker".equals(((AgentEvent.SubAgentCompleted) e).name())) {
                        childCompleted.countDown();
                    }
                });

        assertEquals("done-2", result.content());
        assertEquals(0, nullNonDiscovery.get());
        assertTrue("隐式投递必须以原始参数/调用 ID 命中策略", matchedDeny.get() >= 1);
        for (List<Message> round : parentLlm.messages) {
            assertFalse(TestText.messages(round).contains(CHILD_JOIN_SECRET));
        }
        String injected = TestText.messages(parentLlm.messages.get(2));
        int first = injected.indexOf(ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_DENIED));
        assertTrue(injected.contains(ToolAuthorizationException.safeHint(ToolAuthorizationException.CODE_DENIED)));
        assertTrue(first >= 0);
        assertFalse(injected.contains(CHILD_JOIN_SECRET));
    }

    @Test
    public void gracefulAwaitAllImplicitDeliveryUsesOriginalArguments() {
        CountDownLatch childEntered = new CountDownLatch(1);
        CountDownLatch releaseChild = new CountDownLatch(1);
        AtomicBoolean revoked = new AtomicBoolean(false);
        AtomicInteger nullNonDiscovery = new AtomicInteger();
        AtomicInteger matchedDeny = new AtomicInteger();
        ToolAuthorizationPolicy policy = req -> {
            if (req.discovery()) return ToolAuthorizationDecision.allow();
            if ("worker".equals(req.targetName())) {
                if (req.arguments() == null || req.toolCallId() == null) {
                    nullNonDiscovery.incrementAndGet();
                    return ToolAuthorizationDecision.allow();
                }
                if (revoked.get() && SPAWN_ARGS.equals(req.arguments()) && "c-grace".equals(req.toolCallId())) {
                    matchedDeny.incrementAndGet();
                    return ToolAuthorizationDecision.deny(null, null);
                }
            }
            return ToolAuthorizationDecision.allow();
        };
        ScriptLlm childLlm = new ScriptLlm(i -> {
            childEntered.countDown();
            try { releaseChild.await(3, TimeUnit.SECONDS); } catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            return new ChatResult(CHILD_JOIN_SECRET, null);
        });
        ToolRegistry registry = new ToolRegistry();
        registry.registerSubAgent("worker", "后台").systemPrompt("w").llm(childLlm).build();
        registry.register("noop", "无副作用").handle(args -> "noop-ok");

        java.util.concurrent.ScheduledExecutorService scheduler = Executors.newSingleThreadScheduledExecutor();
        try {
            ScriptLlm parentLlm = new ScriptLlm(i -> {
                if (i == 0) {
                    return FakeRunLlm.toolCalls(new ToolCall("c-grace", "worker", SPAWN_ARGS));
                }
                if (i == 1) {
                    return FakeRunLlm.toolCalls(new ToolCall("n1", "noop", "{}"));
                }
                return new ChatResult("unexpected", null);
            }, (idx, msgs) -> {
                if (idx == 1) {
                    // 子代理在 graceful awaitAll 等待期间完成：先确保已进入子 LLM，再撤销并完成结果就绪
                    scheduler.schedule(() -> {
                        try {
                            childEntered.await(2, TimeUnit.SECONDS);
                        } catch (InterruptedException e) {
                            Thread.currentThread().interrupt();
                        }
                        revoked.set(true);
                        releaseChild.countDown();
                    }, 200, TimeUnit.MILLISECONDS);
                }
            });
            List<AgentEvent> events = Collections.synchronizedList(new ArrayList<>());
            ChatResult result = Agent.builder(parentLlm, registry)
                    .maxIterations(1).graceTurns(1).awaitTimeoutMs(2000).build()
                    .runWithContext(context(policy), "go", events::add);

            assertFalse(result.content() != null && result.content().contains(CHILD_JOIN_SECRET));
            for (List<Message> round : parentLlm.messages) {
                assertFalse(TestText.messages(round).contains(CHILD_JOIN_SECRET));
            }
            assertEquals(0, nullNonDiscovery.get());
            assertTrue("graceful awaitAll 隐式投递必须命中原始参数/调用 ID", matchedDeny.get() >= 1);
            boolean sawFixedDenial = false;
            for (AgentEvent e : events) {
                if (e instanceof AgentEvent.ToolDenied) {
                    AgentEvent.ToolDenied d = (AgentEvent.ToolDenied) e;
                    if ("worker".equals(d.toolName())
                            && ToolAuthorizationException.CODE_DENIED.equals(d.publicCode())) {
                        assertFalse(TestText.event(d).contains(CHILD_JOIN_SECRET));
                        sawFixedDenial = true;
                    }
                }
            }
            assertTrue(sawFixedDenial);
        } finally {
            scheduler.shutdownNow();
        }
    }

    private static String traceDump(InMemoryTraceStore store, String runtimeId) {
        StringBuilder sb = new StringBuilder();
        for (Span span : store.getTrace(runtimeId).orElseThrow(AssertionError::new).spans()) {
            sb.append(span.name()).append(span.error()).append(' ')
                    .append(TraceSerializer.serializeAttributes(span.attributes()));
        }
        return sb.toString();
    }
}
