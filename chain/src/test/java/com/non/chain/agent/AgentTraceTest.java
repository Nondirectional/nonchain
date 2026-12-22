package com.non.chain.agent;

import com.non.chain.ChatChunk;
import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.callback.event.TokenUsage;
import com.non.chain.memory.ChatMemory;
import com.non.chain.provider.LLM;
import com.non.chain.tool.ToolCall;
import com.non.chain.tool.ToolRegistry;
import com.non.chain.trace.InMemoryTraceStore;
import com.non.chain.trace.Span;
import com.non.chain.trace.SpanAttributes;
import com.non.chain.trace.Trace;
import com.non.chain.trace.TraceRuntimeIds;
import org.junit.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Optional;

import static org.junit.Assert.*;

/**
 * Agent 执行链路遥测测试：单 Agent run → 树结构正确、runtimeId 回填、工具 span 父子关系。
 */
public class AgentTraceTest {

    /** 可编程 mock LLM：按预设顺序返回结果（复用 SubAgentTest 风格，独立实例避免跨测试串扰）。 */
    static class MockLLM implements LLM {
        private final List<ChatResult> responses;
        private long contextWindow = -1;
        private int failureIndex = -1;
        private RuntimeException failure;
        private int callIndex = 0;
        MockLLM(List<ChatResult> responses) { this.responses = responses; }

        @Override public MockLLM contextWindow(long contextWindow) {
            this.contextWindow = contextWindow;
            return this;
        }

        MockLLM failAt(int callIndex, RuntimeException failure) {
            this.failureIndex = callIndex;
            this.failure = failure;
            return this;
        }

        @Override public long contextWindow() {
            return contextWindow;
        }

        private ChatResult nextResponse() {
            if (callIndex == failureIndex) {
                throw failure;
            }
            return responses.get(callIndex++);
        }

        @Override public ChatResult chat(String s, String u, com.non.chain.OutputFormat f) { throw new UnsupportedOperationException(); }
        @Override public ChatResult chat(List<Message> m, com.non.chain.OutputFormat f) { throw new UnsupportedOperationException(); }
        @Override public ChatResult chat(String s, String u, List<com.non.chain.tool.Tool> t, com.non.chain.OutputFormat f) { throw new UnsupportedOperationException(); }
        @Override public ChatResult chat(List<Message> messages, List<com.non.chain.tool.Tool> tools, com.non.chain.OutputFormat f) {
            return nextResponse();
        }
        @Override public ChatResult streamChat(String s, String u, com.non.chain.OutputFormat f, java.util.function.Consumer<ChatChunk> c) { throw new UnsupportedOperationException(); }
        @Override public ChatResult streamChat(List<Message> m, com.non.chain.OutputFormat f, java.util.function.Consumer<ChatChunk> c) { throw new UnsupportedOperationException(); }
        @Override public ChatResult streamChat(String s, String u, List<com.non.chain.tool.Tool> t, com.non.chain.OutputFormat f, java.util.function.Consumer<ChatChunk> c) { throw new UnsupportedOperationException(); }
        @Override public ChatResult streamChat(List<Message> messages, List<com.non.chain.tool.Tool> tools, com.non.chain.OutputFormat f, java.util.function.Consumer<ChatChunk> callback) {
            ChatResult response = nextResponse();
            if (response.content() != null && !response.content().isEmpty()) {
                callback.accept(new ChatChunk(response.content(), null, null, null));
            }
            if (response.hasToolCalls()) {
                List<ChatChunk.DeltaToolCall> deltas = new ArrayList<>();
                for (int i = 0; i < response.toolCalls().size(); i++) {
                    ToolCall tc = response.toolCalls().get(i);
                    deltas.add(new ChatChunk.DeltaToolCall(i, tc.id(), tc.name(), tc.arguments()));
                }
                callback.accept(new ChatChunk(null, null, deltas, null));
            }
            callback.accept(new ChatChunk(null, null, null, "stop"));
            return response;
        }
    }

    static class FailingChatMemory implements ChatMemory {
        private final List<Message> messages = new ArrayList<>();
        private final int failOnAdd;
        private final RuntimeException failure;
        private int addCalls = 0;

        FailingChatMemory(int failOnAdd, RuntimeException failure) {
            this.failOnAdd = failOnAdd;
            this.failure = failure;
        }

        @Override public String conversationId() { return "trace-memory"; }

        @Override public void add(Message message) {
            addCalls++;
            if (addCalls == failOnAdd) {
                throw failure;
            }
            messages.add(message);
        }

        @Override public void addAll(List<Message> messages) { this.messages.addAll(messages); }
        @Override public List<Message> messages() { return new ArrayList<>(messages); }
        @Override public void clear() { messages.clear(); }
    }

    private static ChatResult reply(String content) { return new ChatResult(content, null); }
    private static ChatResult toolCall(String callId, String toolName, String argsJson) {
        return new ChatResult("", null, Collections.singletonList(new ToolCall(callId, toolName, argsJson)));
    }

    private static AgentEvent.Complete completeEvent(List<AgentEvent> events) {
        AgentEvent.Complete complete = (AgentEvent.Complete) events.stream()
                .filter(event -> event instanceof AgentEvent.Complete)
                .findFirst().orElse(null);
        assertNotNull("应发出 Complete 事件", complete);
        return complete;
    }

    private static Span agentRoot(Trace trace) {
        Span root = trace.spans().stream()
                .filter(span -> "agent_run".equals(span.type()) && span.parentSpanId() == null)
                .findFirst().orElse(null);
        assertNotNull("trace 应包含 agent_run 根 span", root);
        return root;
    }

    @Test
    public void singleAgentRunProducesAgentRunRootWithLlmAndToolSpans() {
        InMemoryTraceStore store = new InMemoryTraceStore();
        MockLLM llm = new MockLLM(Arrays.asList(
                toolCall("c1", "search", "{\"q\":\"x\"}"),
                reply("最终答案")
        ));
        ToolRegistry registry = new ToolRegistry();
        registry.register("search", "搜索").handle(args -> "搜索结果");

        Agent agent = Agent.builder(llm, registry)
                .systemPrompt("你是助手")
                .trace(store)
                .build();

        ChatResult result = agent.run("查询");

        // 成功路径：runtimeId 回填到 ChatResult
        String runtimeId = result.runtimeId();
        assertNotNull("成功路径应回填 runtimeId", runtimeId);

        Optional<Trace> opt = store.getTrace(runtimeId);
        assertTrue(opt.isPresent());
        Trace trace = opt.get();
        assertEquals(runtimeId, trace.runtimeId());

        // 树结构：1 agent_run 根 + 2 llm span（两轮）+ 1 tool span
        long agentRunCount = trace.spans().stream().filter(s -> "agent_run".equals(s.type())).count();
        long llmCount = trace.spans().stream().filter(s -> "llm".equals(s.type())).count();
        long toolCount = trace.spans().stream().filter(s -> "tool".equals(s.type())).count();
        assertEquals(1, agentRunCount);
        assertEquals(2, llmCount);
        assertEquals(1, toolCount);

        // agent_run 根：parentSpanId=null，runtimeId=自身 spanId
        Span root = trace.spans().stream().filter(s -> "agent_run".equals(s.type())).findFirst().get();
        assertNull(root.parentSpanId());
        assertEquals(root.spanId(), root.runtimeId());
        // 根载荷
        assertEquals("你是助手", root.attributes().get(SpanAttributes.SYSTEM_PROMPT));

        // tool span 的 parent 应是第一轮的 llm span
        Span toolSpan = trace.spans().stream().filter(s -> "tool".equals(s.type())).findFirst().get();
        Span firstLlm = trace.spans().stream().filter(s -> "llm".equals(s.type()))
                .min(java.util.Comparator.comparingLong(Span::startTimeMs)).get();
        assertEquals("tool span 应挂在触发它的 llm 调用下", firstLlm.spanId(), toolSpan.parentSpanId());
        // tool 载荷
        assertEquals("search", toolSpan.attributes().get(SpanAttributes.TOOL_NAME));
        assertEquals("搜索结果", toolSpan.attributes().get(SpanAttributes.RESULT));
    }

    @Test
    public void noTraceWhenStoreNotConfigured() {
        // 不配 trace：runtimeId 为 null，行为与现状一致
        MockLLM llm = new MockLLM(Collections.singletonList(reply("ok")));
        ToolRegistry registry = new ToolRegistry();
        Agent agent = Agent.builder(llm, registry).build();
        ChatResult result = agent.run("hi");
        assertNull(result.runtimeId());
    }

    @Test
    public void contextWindowIsConsistentAcrossTraceStreamingAndUnknownWindow() {
        assertContextWindowAcrossModes(8192L, true);
        assertContextWindowAcrossModes(-1L, false);
    }

    private void assertContextWindowAcrossModes(long expectedWindow, boolean declared) {
        for (boolean traceEnabled : new boolean[]{false, true}) {
            for (boolean streaming : new boolean[]{false, true}) {
                MockLLM llm = new MockLLM(Collections.singletonList(reply("窗口结果")));
                if (declared) {
                    llm.contextWindow(expectedWindow);
                }
                InMemoryTraceStore store = traceEnabled ? new InMemoryTraceStore() : null;
                Agent.Builder builder = Agent.builder(llm, new ToolRegistry());
                if (traceEnabled) {
                    builder.trace(store);
                }
                Agent agent = builder.build();

                List<AgentEvent> events = new ArrayList<>();
                ChatResult result = streaming ? agent.run("窗口测试", events::add) : agent.run("窗口测试");

                assertEquals(expectedWindow, result.contextWindow());
                if (traceEnabled) {
                    assertNotNull(result.runtimeId());
                    assertEquals("ok", agentRoot(store.getTrace(result.runtimeId()).get()).status());
                } else {
                    assertNull(result.runtimeId());
                }
                if (streaming) {
                    assertEquals(expectedWindow, completeEvent(events).result().contextWindow());
                }
            }
        }
    }

    @Test
    public void contextWindowAndMetadataPreservedWhenLoopExhausts() {
        for (boolean traceEnabled : new boolean[]{false, true}) {
            for (boolean streaming : new boolean[]{false, true}) {
                ToolCall toolCall = new ToolCall("call_1", "search", "{\"q\":\"x\"}");
                TokenUsage usage = new TokenUsage(9, 3, 12);
                ChatResult partial = new ChatResult("部分结果", null,
                        Collections.singletonList(toolCall), usage);
                MockLLM llm = new MockLLM(Arrays.asList(partial, partial)).contextWindow(8192L);
                ToolRegistry registry = new ToolRegistry();
                registry.register("search", "搜索").handle(args -> "搜索结果");
                InMemoryTraceStore store = traceEnabled ? new InMemoryTraceStore() : null;
                Agent.Builder builder = Agent.builder(llm, registry)
                        .maxIterations(1)
                        .graceTurns(1);
                if (traceEnabled) {
                    builder.trace(store);
                }
                Agent agent = builder.build();

                List<AgentEvent> events = new ArrayList<>();
                ChatResult result = streaming ? agent.run("触发耗尽", events::add) : agent.run("触发耗尽");

                assertEquals(8192L, result.contextWindow());
                assertEquals(1, result.toolCalls().size());
                assertNotNull(result.tokenUsage());
                assertEquals(12L, result.tokenUsage().totalTokens());
                assertEquals(traceEnabled, result.runtimeId() != null);
                if (traceEnabled) {
                    assertEquals("ok", agentRoot(store.getTrace(result.runtimeId()).get()).status());
                }
                if (streaming) {
                    ChatResult eventResult = completeEvent(events).result();
                    assertEquals(result.contextWindow(), eventResult.contextWindow());
                    assertEquals(1, eventResult.toolCalls().size());
                    assertEquals(12L, eventResult.tokenUsage().totalTokens());
                }
            }
        }
    }

    @Test
    public void errorPathAttachesMarkerSoRuntimeIdIsExtractable() {
        // LLM 抛异常 → 失败路径：原异常类型不变，runtimeId 通过 marker 可提取
        InMemoryTraceStore store = new InMemoryTraceStore();
        RuntimeException expected = new RuntimeException("LLM 连接失败");
        LLM throwingLlm = new LLM() {
            @Override public ChatResult chat(String s, String u, com.non.chain.OutputFormat f) { throw new UnsupportedOperationException(); }
            @Override public ChatResult chat(List<Message> m, com.non.chain.OutputFormat f) { throw new UnsupportedOperationException(); }
            @Override public ChatResult chat(String s, String u, List<com.non.chain.tool.Tool> t, com.non.chain.OutputFormat f) { throw new UnsupportedOperationException(); }
            @Override public ChatResult chat(List<Message> m, List<com.non.chain.tool.Tool> t, com.non.chain.OutputFormat f) { throw expected; }
            @Override public ChatResult streamChat(String s, String u, com.non.chain.OutputFormat f, java.util.function.Consumer<ChatChunk> c) { throw new UnsupportedOperationException(); }
            @Override public ChatResult streamChat(List<Message> m, com.non.chain.OutputFormat f, java.util.function.Consumer<ChatChunk> c) { throw new UnsupportedOperationException(); }
            @Override public ChatResult streamChat(String s, String u, List<com.non.chain.tool.Tool> t, com.non.chain.OutputFormat f, java.util.function.Consumer<ChatChunk> c) { throw new UnsupportedOperationException(); }
            @Override public ChatResult streamChat(List<Message> m, List<com.non.chain.tool.Tool> t, com.non.chain.OutputFormat f, java.util.function.Consumer<ChatChunk> c) { throw expected; }
        };
        Agent agent = Agent.builder(throwingLlm, new ToolRegistry()).trace(store).build();

        RuntimeException caught = null;
        try {
            agent.run("触发异常");
        } catch (RuntimeException e) {
            caught = e;
        }
        assertSame(expected, caught);
        // 原异常类型/消息不变（不包装）
        assertEquals("LLM 连接失败", caught.getMessage());
        // runtimeId 可从异常提取
        Optional<String> rid = TraceRuntimeIds.find(caught);
        assertTrue("失败路径应能提取 runtimeId", rid.isPresent());
        // 且能回捞已录制的 trace（agent_run 根 + 失败的 llm span）
        Optional<Trace> trace = store.getTrace(rid.get());
        assertTrue(trace.isPresent());
        assertTrue(trace.get().spans().stream().anyMatch(s -> "agent_run".equals(s.type())));
        Span root = trace.get().spans().stream()
                .filter(s -> "agent_run".equals(s.type())).findFirst().orElse(null);
        assertNotNull(root);
        assertEquals("error", root.status());
        assertEquals("LLM 连接失败", root.error());
        Span errLlm = trace.get().spans().stream()
                .filter(s -> "llm".equals(s.type())).findFirst().orElse(null);
        assertNotNull(errLlm);
        assertEquals("error", errLlm.status());
    }

    @Test
    public void failedRunKeepsCompletedStepsAndOriginalException() {
        for (boolean streaming : new boolean[]{false, true}) {
            InMemoryTraceStore store = new InMemoryTraceStore();
            RuntimeException expected = new RuntimeException("第二轮模型调用失败");
            MockLLM llm = new MockLLM(Collections.singletonList(
                    toolCall("c1", "search", "{\"q\":\"x\"}")))
                    .failAt(1, expected);
            ToolRegistry registry = new ToolRegistry();
            registry.register("search", "搜索").handle(args -> "搜索结果");
            Agent agent = Agent.builder(llm, registry).trace(store).build();

            List<AgentEvent> events = new ArrayList<>();
            RuntimeException caught = null;
            try {
                if (streaming) {
                    agent.run("查询", events::add);
                } else {
                    agent.run("查询");
                }
            } catch (RuntimeException e) {
                caught = e;
            }

            assertSame(expected, caught);
            Optional<String> rid = TraceRuntimeIds.find(caught);
            assertTrue(rid.isPresent());
            Trace trace = store.getTrace(rid.get()).get();
            Span root = agentRoot(trace);
            assertEquals("error", root.status());
            assertEquals("第二轮模型调用失败", root.error());
            assertEquals(1, trace.spans().stream()
                    .filter(s -> "tool".equals(s.type()) && "ok".equals(s.status())).count());
            assertEquals(1, trace.spans().stream()
                    .filter(s -> "llm".equals(s.type()) && "ok".equals(s.status())).count());
            assertEquals(1, trace.spans().stream()
                    .filter(s -> "llm".equals(s.type()) && "error".equals(s.status())).count());
            if (streaming) {
                assertFalse(events.stream().anyMatch(e -> e instanceof AgentEvent.Complete));
            }
        }
    }

    @Test
    public void memorySaveFailureMarksRootSpanAndPreservesRuntimeId() {
        for (boolean streaming : new boolean[]{false, true}) {
            InMemoryTraceStore store = new InMemoryTraceStore();
            RuntimeException expected = new RuntimeException("保存助手回复失败");
            FailingChatMemory memory = new FailingChatMemory(2, expected);
            MockLLM llm = new MockLLM(Collections.singletonList(reply("最终回答")));
            Agent agent = Agent.builder(llm, new ToolRegistry())
                    .memory(memory)
                    .trace(store)
                    .build();

            List<AgentEvent> events = new ArrayList<>();
            RuntimeException caught = null;
            try {
                if (streaming) {
                    agent.run("查询", events::add);
                } else {
                    agent.run("查询");
                }
            } catch (RuntimeException e) {
                caught = e;
            }

            assertSame(expected, caught);
            Optional<String> rid = TraceRuntimeIds.find(caught);
            assertTrue(rid.isPresent());
            Trace trace = store.getTrace(rid.get()).get();
            Span root = agentRoot(trace);
            assertEquals("error", root.status());
            assertEquals("保存助手回复失败", root.error());
            assertEquals(1, trace.spans().stream()
                    .filter(s -> "llm".equals(s.type()) && "ok".equals(s.status())).count());
            if (streaming) {
                assertNotNull(completeEvent(events));
            }
        }
    }

    @Test
    public void traceIsJsonSerializable() {
        InMemoryTraceStore store = new InMemoryTraceStore();
        MockLLM llm = new MockLLM(Collections.singletonList(reply("done")));
        Agent agent = Agent.builder(llm, new ToolRegistry()).trace(store).build();
        ChatResult result = agent.run("hi");

        Trace trace = store.getTrace(result.runtimeId()).get();
        String json = trace.toJson();
        // 往返
        Trace restored = Trace.fromJson(json);
        assertEquals(trace.runtimeId(), restored.runtimeId());
        assertEquals(trace.spans().size(), restored.spans().size());
    }
}
