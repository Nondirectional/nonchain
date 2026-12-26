package com.non.chain.agent;

import com.fasterxml.jackson.databind.ObjectMapper;
import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.tool.Tool;
import com.non.chain.tool.ToolArgs;
import com.non.chain.tool.ToolDef;
import com.non.chain.tool.ToolParam;
import com.non.chain.tool.ToolRegistry;
import org.junit.Test;

import java.util.Collections;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.Assert.*;

public class AgentRunContextTest {

    private static final String HANDLE_MARKER = "HANDLE_SECRET_9f8e7d";
    private static final RunContextKey<String> WORKSPACE = RunContextKey.of("workspace", String.class);
    private static final RunContextKey<Integer> QUOTA = RunContextKey.of("quota", Integer.class);

    private static AgentRunContext context(String user, String session, ToolAuthorizationPolicy policy) {
        return AgentRunContext.builder()
                .identity(AgentRunContext.RunIdentity.builder().userId(user).sessionId(session).build())
                .policy(policy)
                .put(WORKSPACE, HANDLE_MARKER)
                .build();
    }

    @Test
    public void identityRequiresUserAndSessionButTenantOptional() {
        AgentRunContext.RunIdentity identity = AgentRunContext.RunIdentity.builder()
                .userId("u-1").sessionId("s-1").build();
        assertNull(identity.tenantId());
        assertNull(identity.agentId());
        assertEquals("u-1", identity.userId());
        assertEquals("s-1", identity.sessionId());

        try {
            AgentRunContext.RunIdentity.builder().sessionId("s-1").build();
            fail("缺少 userId 应失败");
        } catch (IllegalArgumentException expected) {
        }
        try {
            AgentRunContext.RunIdentity.builder().userId("u-1").build();
            fail("缺少 sessionId 应失败");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void typedKeysAreImmutableAndTypeSafe() {
        AgentRunContext ctx = context("u-1", "s-1", ToolAuthorizationPolicy.allowAll());
        assertEquals(Optional.of(HANDLE_MARKER), ctx.get(WORKSPACE));
        assertEquals(HANDLE_MARKER, ctx.require(WORKSPACE));
        assertEquals(Optional.empty(), ctx.get(RunContextKey.of("workspace", String.class)));
        assertFalse(ctx.get(QUOTA).isPresent());
        try {
            ctx.require(QUOTA);
            fail("缺少键应抛异常");
        } catch (IllegalStateException expected) {
        }
        try {
            @SuppressWarnings({"unchecked", "rawtypes"})
            RunContextKey raw = WORKSPACE;
            AgentRunContext.builder()
                    .identity(AgentRunContext.RunIdentity.builder().userId("u").sessionId("s").build())
                    .put(raw, 123)
                    .build();
            fail("类型不匹配应失败");
        } catch (IllegalArgumentException expected) {
        }
    }

    @Test
    public void redactedToStringAndNoSerializationOfHandle() throws Exception {
        AgentRunContext ctx = context("USER_SECRET_abc", "SESSION_SECRET_xyz", ToolAuthorizationPolicy.allowAll());
        String dump = ctx.toString() + ctx.identity() + WORKSPACE;
        assertFalse(dump.contains(HANDLE_MARKER));
        assertFalse(dump.contains("USER_SECRET_abc"));
        assertFalse(dump.contains("SESSION_SECRET_xyz"));

        ToolRegistry registry = new ToolRegistry();
        registry.register("read_doc", "读取文档")
                .param("path", "string", "路径", true)
                .handle(args -> args.getString("path"));
        Tool schema = registry.getRegularTools().get(0);
        assertFalse(schema.toFunctionDefinition().parameters().orElseThrow(AssertionError::new)._additionalProperties().toString().contains(HANDLE_MARKER));

        try {
            new ObjectMapper().writeValueAsString(ctx);
            fail("运行上下文不应可序列化");
        } catch (Exception expected) {
            assertFalse(expected.toString().contains(HANDLE_MARKER));
        }
    }

    @Test
    public void scopedEntriesRejectNullContextAndLegacyCallsStayUnambiguous() {
        FakeRunLlm llm = new FakeRunLlm(new ChatResult("ok", null));
        ToolRegistry registry = new ToolRegistry();
        Agent agent = Agent.builder(llm, registry).build();

        try {
            agent.runWithContext(null, "hi");
            fail("runWithContext(null, String) 必须 fail-fast");
        } catch (IllegalArgumentException expected) {
        }
        try {
            agent.runWithContext(null, "hi", e -> {});
            fail("runWithContext(null, String, consumer) 必须 fail-fast");
        } catch (IllegalArgumentException expected) {
        }
        try {
            agent.runWithContext(null, Collections.singletonList(Message.user("hi")));
            fail("runWithContext(null, List) 必须 fail-fast");
        } catch (IllegalArgumentException expected) {
        }
        try {
            agent.runWithContext(null, Collections.singletonList(Message.user("hi")), e -> {});
            fail("runWithContext(null, List, consumer) 必须 fail-fast");
        } catch (IllegalArgumentException expected) {
        }
        try {
            registry.execute("read_doc", "{}", null);
            fail("registry.execute(..., null) 必须 fail-fast");
        } catch (IllegalArgumentException expected) {
        }

        // 既有 run(String, Consumer) 保持唯一可解析（显式 String 转换避免原有的 String/List 二义）
        assertEquals("ok", agent.run((String) null, e -> {}).content());
        assertEquals("ok", agent.run("hi").content());
    }

    @Test
    public void toolArgsAndAnnotatedToolReceiveHostContextOnly() {
        AtomicReference<AgentRunContext> handlerCtx = new AtomicReference<>();
        ToolRegistry registry = new ToolRegistry();
        registry.register("read_doc", "读取文档").handle(args -> {
            handlerCtx.set(args.runContext());
            assertFalse(args.toString().contains(HANDLE_MARKER));
            return args.runContext().require(WORKSPACE);
        });
        AgentRunContext ctx = context("u-1", "s-1", ToolAuthorizationPolicy.allowAll());

        assertEquals(HANDLE_MARKER, registry.execute("read_doc", "{}", ctx));
        assertSame(ctx, handlerCtx.get());
        assertFalse(handlerCtx.get().toString().contains(HANDLE_MARKER));

        // legacy 入口 ToolCallContext 仍返回 null runContext
        ToolCallContext legacy = new ToolCallContext("id", "read_doc", "{}", Message.user("hi"));
        assertNull(legacy.runContext());
        ToolCallContext scoped = new ToolCallContext("id", "read_doc", "{}", Message.user("hi"), ctx);
        assertSame(ctx, scoped.runContext());
    }

    public static class ContextAwareTool {
        static final AtomicInteger CALLS = new AtomicInteger();

        @ToolDef(name = "annotated_context_tool", description = "宿主上下文注入工具")
        public String execute(@ToolParam(name = "path", description = "路径") String path,
                              AgentRunContext context) {
            CALLS.incrementAndGet();
            return path + ":" + context.require(WORKSPACE);
        }
    }

    @Test
    public void annotatedContextParameterIsInjectedNotInSchema() {
        ContextAwareTool.CALLS.set(0);
        ToolRegistry registry = new ToolRegistry().scan(new ContextAwareTool());
        Tool tool = registry.getTools().get(0);
        String schema = tool.toFunctionDefinition().parameters().orElseThrow(AssertionError::new)._additionalProperties().toString();
        assertTrue(schema.contains("path"));
        assertFalse(schema.contains("AgentRunContext"));
        assertFalse(schema.contains("\"context\""));

        AgentRunContext ctx = context("u-1", "s-1", ToolAuthorizationPolicy.allowAll());
        assertEquals("a.txt:" + HANDLE_MARKER,
                registry.execute("annotated_context_tool", "{\"path\":\"a.txt\"}", ctx));
        assertEquals(1, ContextAwareTool.CALLS.get());
        try {
            registry.execute("annotated_context_tool", "{\"path\":\"a.txt\"}");
            fail("legacy 入口调用需宿主上下文的工具应失败");
        } catch (IllegalArgumentException expected) {
        }
        assertEquals(1, ContextAwareTool.CALLS.get());
    }
}
