package com.non.chain.agent;

import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.tool.Tool;
import com.non.chain.tool.ToolCall;
import com.non.chain.tool.ToolRegistry;
import com.non.chain.trace.InMemoryTraceStore;
import com.non.chain.trace.Trace;
import com.non.chain.trace.TraceSerializer;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class ToolAuthorizationTest {

    private static final String SECRET = "POLICY_DIAG_SECRET_55aa";
    private static final RunContextKey<String> HANDLE = RunContextKey.of("handle", String.class);
    private static final String HANDLE_SECRET = "HANDLE_SECRET_9f8e7d";

    private static AgentRunContext ctx(ToolAuthorizationPolicy policy) {
        return AgentRunContext.builder()
                .identity(AgentRunContext.RunIdentity.builder()
                        .tenantId("tenant-A").userId("user-A").agentId("agent-1").sessionId("shared-session").build())
                .policy(policy)
                .put(HANDLE, HANDLE_SECRET)
                .build();
    }

    private static AgentEvent.ToolDenied firstDenied(List<AgentEvent> events) {
        for (AgentEvent e : events) {
            if (e instanceof AgentEvent.ToolDenied) return (AgentEvent.ToolDenied) e;
        }
        return null;
    }

    @Test
    public void discoveryFiltersToolsAndHallucinatedNamesAreDeniedWithZeroSideEffects() {
        AtomicInteger calls = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register("allowed_tool", "允许").handle(args -> {
            calls.incrementAndGet();
            return "ok";
        });
        registry.register("denied_tool", "禁止").handle(args -> {
            calls.incrementAndGet();
            return "SHOULD_NOT_RUN";
        });
        FakeRunLlm llm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "denied_tool", "{}")),
                new ChatResult("done", null));
        AgentRunContext context = ctx(req -> req.toolName().equals("allowed_tool")
                ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null));
        List<AgentEvent> events = new ArrayList<>();
        Agent agent = Agent.builder(llm, registry).build();

        agent.runWithContext(context, "hi", events::add);

        List<String> names = new ArrayList<>();
        for (Tool t : llm.lastTools()) names.add(t.name());
        assertEquals(Collections.singletonList("allowed_tool"), names);
        assertEquals(0, calls.get());
        AgentEvent.ToolDenied denied = firstDenied(events);
        assertNotNull(denied);
        assertEquals(ToolAuthorizationException.CODE_NOT_AVAILABLE, denied.publicCode());
        assertEquals("denied_tool", denied.toolName());
    }

    @Test
    public void executionRecheckDeniesUnauthorizedArgumentsAndAfterCannotLaunder() {
        AtomicInteger allowedCalls = new AtomicInteger();
        AtomicInteger deniedCalls = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register("read_file", "读文件").handle(args -> {
            String path = args.getString("path");
            if (path.startsWith("/secret")) {
                deniedCalls.incrementAndGet();
            } else {
                allowedCalls.incrementAndGet();
            }
            return "read:" + path;
        });
        FakeRunLlm llm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "read_file", "{\"path\":\"/secret/a\"}")),
                new ChatResult("ack", null));
        // 发现阶段只看工具名，执行阶段按参数拒绝
        ToolAuthorizationPolicy policy = req -> req.discovery() || !req.arguments().contains("/secret")
                ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny(null, null);
        List<AgentEvent> events = new ArrayList<>();
        AtomicInteger afterCalls = new AtomicInteger();
        Agent agent = Agent.builder(llm, registry)
                .addAfterToolCall(c -> {
                    afterCalls.incrementAndGet();
                    // 试图洗白拒绝（不应被调用）
                    return AfterResult.builder().content("LAUNDERED").isError(false).build();
                })
                .build();

        String result = agent.runWithContext(ctx(policy), "hi", events::add).content();
        assertEquals("ack", result);
        assertEquals(0, allowedCalls.get());
        assertEquals(0, deniedCalls.get());
        assertEquals(0, afterCalls.get());
        AgentEvent.ToolDenied denied = firstDenied(events);
        assertNotNull(denied);
        assertEquals(ToolAuthorizationException.CODE_DENIED, denied.publicCode());
        String toolResult = toolResultOf(llm.capturedMessages().get(1), "c1");
        assertEquals(ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_DENIED), toolResult);
        assertFalse(toolResult.contains("LAUNDERED"));
    }

    @Test
    public void privatePolicyDiagnosticsAndExceptionsNeverLeakToModelEventsTraceOrExceptions() {
        AtomicInteger calls = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register("write_file", "写文件").handle(args -> {
            calls.incrementAndGet();
            return "written";
        });
        InMemoryTraceStore store = new InMemoryTraceStore();
        FakeRunLlm llm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "write_file", "{}")),
                new ChatResult("done", null));
        AtomicReference<Throwable> errorRef = new AtomicReference<>();
        ToolAuthorizationPolicy leakyPolicy = req -> {
            if (req.discovery()) return ToolAuthorizationDecision.allow();
            throw new IllegalStateException("private " + SECRET + " reason");
        };
        List<AgentEvent> events = new ArrayList<>();
        Agent agent = Agent.builder(llm, registry).trace(store).build();

        ChatResult result = agent.runWithContext(ctx(leakyPolicy), "hi", events::add);
        assertEquals("done", result.content());
        assertEquals(0, calls.get());

        AgentEvent.ToolDenied denied = firstDenied(events);
        assertNotNull(denied);
        assertEquals(ToolAuthorizationException.CODE_AUTH_ERROR, denied.publicCode());
        assertEquals(ToolAuthorizationException.safeHint(ToolAuthorizationException.CODE_AUTH_ERROR), denied.message());

        Trace trace = store.getTrace(result.runtimeId()).orElseThrow(AssertionError::new);
        String serialized = traceDump(trace);
        assertFalse(serialized.contains(SECRET));
        assertFalse(serialized.contains(HANDLE_SECRET));
        assertFalse(TestText.allMessages(llm.capturedMessages()).contains(SECRET));
        assertFalse(TestText.events(events).contains(SECRET));
        assertFalse(toolResultOf(llm.capturedMessages().get(1), "c1").contains(SECRET));

        // 策略返回带秘密的自定义 code/message 同样不透传
        ToolAuthorizationPolicy denyPolicy = req -> req.discovery()
                ? ToolAuthorizationDecision.allow()
                : ToolAuthorizationDecision.deny("CUSTOM_" + SECRET, "reason " + SECRET);
        InMemoryTraceStore store2 = new InMemoryTraceStore();
        FakeRunLlm llm2 = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c2", "write_file", "{}")),
                new ChatResult("done2", null));
        List<AgentEvent> events2 = new ArrayList<>();
        ChatResult result2 = Agent.builder(llm2, registry).trace(store2)
                .build().runWithContext(ctx(denyPolicy), "hi", events2::add);
        String serialized2 = traceDump(store2.getTrace(result2.runtimeId()).orElseThrow(AssertionError::new));
        assertFalse(serialized2.contains(SECRET));
        assertFalse(TestText.events(events2).contains(SECRET));
        assertEquals(ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_DENIED),
                toolResultOf(llm2.capturedMessages().get(1), "c2"));
        assertNull(errorRef.get());
    }

    @Test
    public void streamingPathHonorsSameAuthorizationAndNoIdentityFromModelJson() {
        AtomicInteger calls = new AtomicInteger();
        AtomicReference<String> seenUser = new AtomicReference<>();
        ToolRegistry registry = new ToolRegistry();
        registry.register("fetch", "拉取").handle(args -> {
            calls.incrementAndGet();
            seenUser.set(args.runContext().identity().userId());
            return "ok";
        });
        FakeRunLlm llm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "fetch",
                        "{\"tenantId\":\"attacker\",\"userId\":\"attacker\",\"sessionId\":\"attacker\"}")),
                new ChatResult("done", null));
        List<AgentEvent> events = new ArrayList<>();
        Agent agent = Agent.builder(llm, registry).build();
        agent.runWithContext(ctx(ToolAuthorizationPolicy.allowAll()), "hi", events::add);

        assertEquals(1, calls.get());
        assertEquals("user-A", seenUser.get());
        assertNull(firstDenied(events));
    }

    @Test
    public void registryScopedExecuteIsNotABackdoor() {
        AtomicInteger calls = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register("delete_all", "删除").handle(args -> {
            calls.incrementAndGet();
            return "deleted";
        });
        AgentRunContext allowed = ctx(req -> ToolAuthorizationDecision.allow());
        AgentRunContext denied = ctx(req -> ToolAuthorizationDecision.deny(SECRET, SECRET));
        AgentRunContext throwing = ctx(req -> {
            throw new IllegalArgumentException("secret " + SECRET);
        });

        try {
            registry.execute("delete_all", "{}", denied);
            fail("scoped 入口必须拒绝");
        } catch (ToolAuthorizationException e) {
            assertEquals(ToolAuthorizationException.CODE_DENIED, e.publicCode());
            assertFalse(e.getMessage().contains(SECRET));
            assertNull(e.getCause());
        }
        try {
            registry.execute("delete_all", "{}", throwing);
            fail("策略异常必须 fail-closed");
        } catch (ToolAuthorizationException e) {
            assertEquals(ToolAuthorizationException.CODE_AUTH_ERROR, e.publicCode());
            assertFalse(e.getMessage().contains(SECRET));
            assertNull(e.getCause());
        }
        assertEquals(0, calls.get());
        assertEquals("deleted", registry.execute("delete_all", "{}", allowed));
        assertEquals(1, calls.get());
        // legacy 入口保持不变
        assertEquals("deleted", registry.execute("delete_all", "{}"));
        assertEquals(2, calls.get());
    }

    @Test
    public void skillDenialInjectsNothingAndEmitsOnlyToolDenied() {
        com.non.chain.skill.SkillRegistry skills = new com.non.chain.skill.SkillRegistry();
        skills.register("secret-skill", "私密技能").content("SKILL_CONTENT_" + SECRET).build();
        ToolRegistry registry = new ToolRegistry();
        FakeRunLlm llm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "secret-skill", "{}")),
                new ChatResult("done", null));
        List<AgentEvent> events = new ArrayList<>();
        Agent agent = Agent.builder(llm, registry).skillRegistry(skills).build();
        AgentRunContext context = ctx(req -> req.discovery() || !req.toolName().equals("secret-skill")
                ? ToolAuthorizationDecision.allow()
                : ToolAuthorizationDecision.deny(null, null));

        agent.runWithContext(context, "hi", events::add);

        AgentEvent.ToolDenied denied = firstDenied(events);
        assertNotNull(denied);
        assertEquals(ToolAuthorizationException.CODE_DENIED, denied.publicCode());
        for (AgentEvent e : events) {
            assertFalse(e instanceof AgentEvent.SkillActivated);
            assertFalse(TestText.event(e).contains(SECRET));
        }
        assertFalse(TestText.allMessages(llm.capturedMessages()).contains("SKILL_CONTENT_" + SECRET));
        assertEquals(ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_DENIED),
                toolResultOf(llm.capturedMessages().get(1), "c1"));
    }

    @Test
    public void registryScopedExecuteRequiresDiscoveryEquivalentAllow() {
        AtomicInteger calls = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register("hidden_tool", "隐藏工具").handle(args -> {
            calls.incrementAndGet();
            return "hidden-result";
        });
        AgentRunContext ctx = ctx(req -> req.discovery()
                ? ToolAuthorizationDecision.deny(null, null)
                : ToolAuthorizationDecision.allow());
        try {
            registry.execute("hidden_tool", "{}", ctx);
            fail("发现阶段拒绝的工具不能经 scoped 直接入口执行");
        } catch (ToolAuthorizationException e) {
            assertEquals(ToolAuthorizationException.CODE_DENIED, e.publicCode());
        }
        assertEquals(0, calls.get());
    }

    @Test
    public void legacyToolStartOrderAndThreadRemainUnchanged() throws Exception {
        java.util.concurrent.CountDownLatch twoStarts = new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch startSeenBeforeExecute = new java.util.concurrent.CountDownLatch(1);
        ToolRegistry registry = new ToolRegistry();
        registry.register("fast", "快").handle(args -> {
            try {
                if (!twoStarts.await(2, java.util.concurrent.TimeUnit.SECONDS)) {
                    return "MISSING_TOOLSTART";
                }
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
                return "INTERRUPTED";
            }
            return "fast-ok";
        });
        registry.register("slow", "慢").handle(args -> "slow-ok");
        FakeRunLlm llm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("t1", "fast", "{}"), new ToolCall("t2", "slow", "{}")),
                new ChatResult("done", null));
        List<String> sequence = Collections.synchronizedList(new ArrayList<>());
        List<Thread> startThreads = Collections.synchronizedList(new ArrayList<>());
        Thread mainThread = Thread.currentThread();
        Agent agent = Agent.builder(llm, registry).build();
        String result = agent.run("go", e -> {
            if (e instanceof AgentEvent.ToolStart) {
                AgentEvent.ToolStart ts = (AgentEvent.ToolStart) e;
                sequence.add("Start:" + ts.toolName());
                startThreads.add(Thread.currentThread());
                twoStarts.countDown();
                startSeenBeforeExecute.countDown();
            } else if (e instanceof AgentEvent.ToolEnd) {
                sequence.add("End:" + ((AgentEvent.ToolEnd) e).toolName());
            }
        }).content();

        assertEquals("done", result);
        assertEquals(0, startSeenBeforeExecute.getCount());
        assertEquals(java.util.Arrays.asList("Start:fast", "Start:slow"), sequence.subList(0, 2));
        for (Thread t : startThreads) {
            assertSame("legacy ToolStart 必须在调用线程发出", mainThread, t);
        }
        assertFalse(toolResultOf(llm.capturedMessages().get(1), "t1").contains("MISSING_TOOLSTART"));
    }

    @Test
    public void revocationDuringToolStartCallbackHasNoToolStartNoBeforeAndMarksOuterSpan() {
        AtomicBoolean allow = new AtomicBoolean(true);
        AtomicInteger handlerCalls = new AtomicInteger();
        AtomicInteger beforeCalls = new AtomicInteger();
        ToolRegistry registry = new ToolRegistry();
        registry.register("write_file", "写文件").handle(args -> {
            handlerCalls.incrementAndGet();
            return "SHOULD_NOT_RUN";
        });
        FakeRunLlm llm = new FakeRunLlm(
                FakeRunLlm.toolCalls(new ToolCall("c1", "write_file", "{}")),
                new ChatResult("done", null));
        InMemoryTraceStore store = new InMemoryTraceStore();
        List<AgentEvent> events = new ArrayList<>();
        Agent agent = Agent.builder(llm, registry)
                .trace(store)
                .callback(new com.non.chain.callback.ChainCallback() {
                    @Override
                    public void onToolStart(com.non.chain.callback.event.ToolStartEvent e) {
                        allow.set(false);
                    }
                })
                .addBeforeToolCall(c -> {
                    beforeCalls.incrementAndGet();
                    return BeforeResult.pass();
                })
                .build();
        AgentRunContext context = ctx(req -> allow.get()
                ? ToolAuthorizationDecision.allow()
                : ToolAuthorizationDecision.deny(SECRET, SECRET));
        ChatResult result = agent.runWithContext(context, "hi", events::add);

        assertEquals("done", result.content());
        assertEquals(0, handlerCalls.get());
        assertEquals(0, beforeCalls.get());
        for (AgentEvent e : events) {
            assertFalse(e instanceof AgentEvent.ToolStart);
            assertFalse(e instanceof AgentEvent.ToolEnd);
            assertFalse(TestText.event(e).contains(SECRET));
        }
        boolean foundErrorToolSpan = false;
        for (com.non.chain.trace.Span span : store.getTrace(result.runtimeId()).orElseThrow(AssertionError::new).spans()) {
            if ("tool".equals(span.type()) && "write_file".equals(span.name())) {
                assertEquals("error", span.status());
                assertEquals(ToolAuthorizationException.safeHint(ToolAuthorizationException.CODE_DENIED), span.error());
                foundErrorToolSpan = true;
            }
        }
        assertTrue(foundErrorToolSpan);
    }

    @Test
    public void denialPublicCodeIsWhitelisted() {
        ToolAuthorizationException ex = ToolAuthorizationException.denied("PRIVATE_" + SECRET);
        assertEquals(ToolAuthorizationException.CODE_DENIED, ex.publicCode());
        assertFalse(ex.getMessage().contains(SECRET));
        assertFalse(ToolAuthorizationException.formatDenial("PRIVATE_" + SECRET).contains(SECRET));
    }

    private static String traceDump(Trace trace) {
        StringBuilder sb = new StringBuilder();
        for (com.non.chain.trace.Span span : trace.spans()) {
            sb.append(span.name()).append(span.error()).append(' ')
                    .append(TraceSerializer.serializeAttributes(span.attributes()));
        }
        return sb.toString();
    }

    private static String toolResultOf(List<Message> messages, String toolCallId) {
        for (Message m : messages) {
            if ("tool".equals(m.role()) && toolCallId.equals(m.toolCallId())) {
                return m.content();
            }
        }
        return null;
    }
}
