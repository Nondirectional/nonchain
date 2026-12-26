package com.non.chain.agent;

import com.non.chain.ChatResult;
import com.non.chain.callback.ChainCallback;
import com.non.chain.callback.event.LlmCompleteEvent;
import com.non.chain.callback.event.LlmErrorEvent;
import com.non.chain.callback.event.LlmStartEvent;
import com.non.chain.callback.event.TokenUsage;
import com.non.chain.callback.event.ToolCompleteEvent;
import com.non.chain.callback.event.ToolErrorEvent;
import com.non.chain.callback.event.ToolStartEvent;
import com.non.chain.memory.ChatMemory;
import com.non.chain.memory.MessageWindowChatMemory;
import com.non.chain.tool.ToolCall;
import com.non.chain.tool.ToolRegistry;
import com.non.chain.trace.InMemoryTraceStore;
import com.non.chain.trace.Trace;
import com.non.chain.trace.TraceRuntimeIds;
import org.junit.Test;

import java.io.PrintWriter;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static com.non.chain.agent.AgentContextException.Code.*;
import static org.junit.Assert.*;

public class AgentContextPrivacyTest {

    static final String SECRET = "synthetic-private-marker";
    private static final AgentRunContext CONTEXT =
            AgentContextProviderTest.context("privacy-fixture", ToolAuthorizationPolicy.allowAll());

    @Test
    public void suppressesContentFromBothToolAndModelObservationPaths() {
        CountingCallback callback = new CountingCallback();
        InMemoryTraceStore store = new InMemoryTraceStore();
        AtomicInteger parentTurn = new AtomicInteger();
        AdvancedFakeLlm parent = new AdvancedFakeLlm(250, request -> {
            if (parentTurn.getAndIncrement() == 0) {
                return new ChatResult(SECRET, SECRET,
                        List.of(new ToolCall(SECRET, "read_fixture", "{\"input\":\"" + SECRET + "\"}"),
                                new ToolCall("error-id", "error_fixture", "{}"),
                                new ToolCall("denied-id", SECRET, "{}"),
                                new ToolCall("delegate-id", "fixture_child", "{\"task\":\"" + SECRET + "\"}")));
            }
            assertTrue(request.contains("[TOOL_FAILED] TOOL_EXECUTION_FAILED"));
            assertTrue(request.contains("TOOL_NOT_AVAILABLE"));
            return new ChatResult("response " + SECRET, "thinking " + SECRET, List.of(), new TokenUsage(43, 7, 50));
        });
        AdvancedFakeLlm child = new AdvancedFakeLlm(200, request -> new ChatResult("child " + SECRET, SECRET));
        ToolRegistry registry = new ToolRegistry();
        registry.register("read_fixture", "demo").handle(args -> "tool output " + SECRET);
        registry.register("error_fixture", "demo").handle(args -> { throw diagnostic(); });
        registry.registerSubAgent("fixture_child", "demo").systemPrompt(SECRET).llm(child).build();
        Agent agent = Agent.builder(parent, registry).systemPrompt(SECRET).trace(store).callback(callback)
                .contextProvider(ctx -> ContextSnapshot.of("platform " + SECRET, List.of(SECRET)))
                .tokenBudget(TokenBudget.of(10, (m, p, t, s) -> 1)).build();
        List<AgentEvent> events = new ArrayList<>();

        ChatResult result = agent.runWithContext(CONTEXT, "hello", events::add);

        assertEquals("response " + SECRET, result.content());
        assertEquals("thinking " + SECRET, result.thinkingContent());
        assertEquals(0, callback.count.get());
        assertTrue(parent.requests.stream().allMatch(request -> request.streaming && request.options.privateContext()));
        assertEquals(1, child.requests.size());
        assertTrue(child.requests.get(0).streaming);
        assertTrue(child.requests.get(0).options.privateContext());
        assertEquals(5, events.size());
        assertTrue(events.stream().allMatch(event -> event instanceof AgentEvent.RoundStart
                || event instanceof AgentEvent.RoundEnd || event instanceof AgentEvent.Complete));
        ChatResult completion = ((AgentEvent.Complete) events.get(4)).result();
        assertNull(completion.content());
        assertNull(completion.thinkingContent());
        assertTrue(completion.toolCalls().isEmpty());
        assertEquals(250, completion.contextWindow());
        assertEquals(50, completion.tokenUsage().totalTokens());
        Trace trace = store.getTrace(result.runtimeId()).orElseThrow();
        assertEquals(1, trace.spans().size());
        assertEquals("ok", trace.spans().get(0).status());
        assertFalse(trace.toJson().contains(SECRET));
    }

    @Test
    public void neutralizesProviderEstimatorModelAndParallelInterceptorDiagnostics() {
        AdvancedFakeLlm model = new AdvancedFakeLlm(100, request -> new ChatResult("unused", null));
        ChatMemory memory = MessageWindowChatMemory.builder().maxMessages(10).build();
        assertPrivateFailure(CONTEXT_LOAD_FAILED, model, new ToolRegistry(), builder -> builder.memory(memory)
                .contextProvider(ctx -> { throw diagnostic(); }));
        assertTrue(memory.messages().isEmpty());
        assertTrue(model.requests.isEmpty());
        assertPrivateFailure(CONTEXT_LOAD_FAILED, model, new ToolRegistry(), builder -> builder.contextProvider(ctx -> null));
        assertPrivateFailure(TOKEN_ESTIMATE_FAILED, model, new ToolRegistry(), builder -> builder
                .tokenBudget(TokenBudget.of(10, (llm, p, t, s) -> { throw diagnostic(); })));
        assertTrue(model.requests.isEmpty());

        AdvancedFakeLlm broken = new AdvancedFakeLlm(100, request -> { throw diagnostic(); });
        assertPrivateFailure(MODEL_REQUEST_FAILED, broken, new ToolRegistry(), builder -> {});
        assertEquals(1, broken.requests.size());

        ToolRegistry tools = new ToolRegistry();
        tools.register("one", "fixture").handle(args -> "one");
        tools.register("two", "fixture").handle(args -> "two");
        AdvancedFakeLlm calls = new AdvancedFakeLlm(100, request -> FakeRunLlm.toolCalls(
                new ToolCall("id-one", "one", "{}"), new ToolCall("id-two", "two", "{}")));
        assertPrivateFailure(RUN_FAILED, calls, tools,
                builder -> builder.addBeforeToolCall(context -> { throw diagnostic(); }));
        assertPrivateFailure(RUN_FAILED, calls, tools,
                builder -> builder.addAfterToolCall(context -> { throw diagnostic(); }));
    }

    private static void assertPrivateFailure(AgentContextException.Code code, AdvancedFakeLlm llm,
                                             ToolRegistry tools, Consumer<Agent.Builder> configure) {
        CountingCallback callback = new CountingCallback();
        InMemoryTraceStore traces = new InMemoryTraceStore();
        Agent.Builder builder = Agent.builder(llm, tools).systemPrompt(SECRET).trace(traces).callback(callback)
                .contextProvider(ctx -> ContextSnapshot.empty());
        configure.accept(builder);
        Agent agent = builder.build();
        List<AgentEvent> events = new ArrayList<>();
        AgentContextException failure = assertThrows(AgentContextException.class,
                () -> agent.runWithContext(CONTEXT, "test", events::add));
        assertEquals(code, failure.code());
        assertNull(failure.getCause());
        assertFalse(stack(failure).contains(SECRET));
        assertEquals(0, callback.count.get());
        assertEquals(1, events.stream().filter(AgentEvent.AgentError.class::isInstance).count());
        assertFalse(events.stream().anyMatch(AgentEvent.Complete.class::isInstance));
        Exception eventFailure = ((AgentEvent.AgentError) events.get(events.size() - 1)).error();
        assertEquals(code, ((AgentContextException) eventFailure).code());
        assertFalse(stack(eventFailure).contains(SECRET));
        Trace trace = traces.getTrace(TraceRuntimeIds.find(failure).orElseThrow()).orElseThrow();
        assertEquals(1, trace.spans().size());
        assertEquals(code.name(), trace.spans().get(0).error());
        assertFalse(trace.toJson().contains(SECRET));
    }

    static IllegalStateException diagnostic() {
        IllegalStateException exception = new IllegalStateException(SECRET, new RuntimeException(SECRET));
        exception.addSuppressed(new IllegalArgumentException(SECRET));
        return exception;
    }

    private static String stack(Throwable error) {
        StringWriter buffer = new StringWriter();
        error.printStackTrace(new PrintWriter(buffer));
        return buffer.toString();
    }

    static final class CountingCallback implements ChainCallback {
        final AtomicInteger count = new AtomicInteger();

        @Override public void onLlmStart(LlmStartEvent event) { count.incrementAndGet(); }
        @Override public void onLlmComplete(LlmCompleteEvent event) { count.incrementAndGet(); }
        @Override public void onLlmError(LlmErrorEvent event) { count.incrementAndGet(); }
        @Override public void onToolStart(ToolStartEvent event) { count.incrementAndGet(); }
        @Override public void onToolComplete(ToolCompleteEvent event) { count.incrementAndGet(); }
        @Override public void onToolError(ToolErrorEvent event) { count.incrementAndGet(); }
    }
}
