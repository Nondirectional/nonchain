package com.non.chain.provider;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.non.chain.ChatChunk;
import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.OutputFormat;
import com.non.chain.agent.Agent;
import com.non.chain.agent.AgentContextException;
import com.non.chain.agent.AgentEvent;
import com.non.chain.agent.AgentRunContext;
import com.non.chain.agent.ContextSnapshot;
import com.non.chain.agent.TokenBudget;
import com.non.chain.agent.ToolAuthorizationPolicy;
import com.non.chain.callback.ChainCallback;
import com.non.chain.callback.event.LlmCompleteEvent;
import com.non.chain.callback.event.LlmErrorEvent;
import com.non.chain.callback.event.LlmStartEvent;
import com.non.chain.tool.Tool;
import com.non.chain.tool.ToolCall;
import com.non.chain.tool.ToolRegistry;
import com.non.chain.trace.InMemoryTraceStore;
import com.non.chain.trace.TraceRuntimeIds;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import com.sun.net.httpserver.HttpServer;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.Assert.*;

public class AbstractOpenAILLMAgentRequestTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private static final String REFERENCE = "synthetic-wire-reference";
    private static final String CANCEL_TASK = "wire cancellation child task";
    private static final String TOOL_RESULT = "completed fixture tool";

    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private final CountingCallback provider = new CountingCallback();
    private final CountingCallback agentCallback = new CountingCallback();
    private HttpServer server;
    private OpenAICompatibleLLM model;

    @Before
    public void startLocalModel() throws Exception {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            JsonNode request = JSON.readTree(exchange.getRequestBody());
            requests.add(request);
            boolean stream = request.path("stream").asBoolean();
            String messages = request.path("messages").toString();
            boolean failed = messages.contains("force fixture failure");
            String body;
            if (failed) {
                body = "{\"error\":{\"message\":\"" + REFERENCE + "\",\"type\":\"fixture\",\"code\":\"fixture\"}}";
            } else if (stream && messages.contains(CANCEL_TASK) && !messages.contains(TOOL_RESULT)) {
                body = "data: {\"id\":\"fixture\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,"
                        + "\"delta\":{\"tool_calls\":[{\"index\":0,\"id\":\"child-tool\",\"type\":\"function\","
                        + "\"function\":{\"name\":\"cancel_fixture_tool\",\"arguments\":\"{}\"}}]},"
                        + "\"finish_reason\":\"tool_calls\"}]}\n\ndata: [DONE]\n\n";
            } else if (stream) {
                body = "data: {\"id\":\"fixture\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,"
                        + "\"delta\":{\"content\":\"synthetic-wire-\"},\"finish_reason\":null}]}\n\n"
                        + "data: {\"id\":\"fixture\",\"object\":\"chat.completion.chunk\",\"choices\":[{\"index\":0,"
                        + "\"delta\":{\"content\":\"reference\"},\"finish_reason\":\"stop\"}]}\n\n"
                        + "data: [DONE]\n\n";
            } else {
                body = "{\"id\":\"fixture\",\"object\":\"chat.completion\",\"created\":0,\"model\":\"fixture\","
                        + "\"choices\":[{\"index\":0,\"message\":{\"role\":\"assistant\",\"content\":\""
                        + REFERENCE + "\"},\"finish_reason\":\"stop\"}]}";
            }
            byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", stream && !failed ? "text/event-stream" : "application/json");
            exchange.sendResponseHeaders(failed ? 400 : 200, bytes.length);
            try (OutputStream response = exchange.getResponseBody()) {
                response.write(bytes);
            }
        });
        server.start();
        model = new OpenAICompatibleLLM("http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "fixture", "fixture");
        model.contextWindow(300).maxCompletionTokens(30).supportsMultipleSystemMessages(false).callback(provider);
    }

    @After
    public void stopLocalModel() {
        if (server != null) {
            server.stop(0);
        }
    }

    @Test
    public void appliesCapToBothTransportsAndSuppressesBothCallbacksForOnlyPrivateCalls() {
        ToolRegistry registry = new ToolRegistry().register("lookup_fixture", "fixture schema")
                .param("value", "string", "example argument", true).handle(args -> "ok");
        InMemoryTraceStore trace = new InMemoryTraceStore();
        Agent agent = Agent.builder(model, registry).callback(agentCallback).trace(trace)
                .contextProvider(ctx -> ContextSnapshot.of("platform", List.of(REFERENCE)))
                .tokenBudget(TokenBudget.of(12, (active, messages, tools, streaming) -> 1)).build();
        List<AgentEvent> events = new ArrayList<>();

        List<Message> input = List.of(Message.note("ui", "hidden-local"), Message.system("original"),
                Message.system("second system"), Message.user("test"));
        assertEquals(REFERENCE, agent.runWithContext(context(), input).content());
        ChatResult streamed = agent.runWithContext(context(), input, events::add);
        assertEquals(REFERENCE, streamed.content());
        assertFalse(trace.getTrace(streamed.runtimeId()).orElseThrow().toJson().contains(REFERENCE));
        assertEquals(0, agentCallback.starts.get());
        assertEquals(0, agentCallback.completes.get());
        assertEquals(0, provider.starts.get());
        assertEquals(0, provider.completes.get());
        assertEquals(2, requests.size());
        for (int i = 0; i < 2; i++) {
            JsonNode body = requests.get(i);
            assertEquals(12, body.path("max_completion_tokens").asInt());
            assertEquals(i == 1, body.path("stream").asBoolean());
            assertEquals("system", body.path("messages").get(0).path("role").asText());
            assertTrue(body.path("messages").get(0).path("content").asText().startsWith("platform"));
            assertTrue(body.path("messages").get(2).path("content").asText().contains(REFERENCE));
            assertEquals("user", body.path("messages").get(2).path("role").asText());
            assertFalse(body.toString().contains("hidden-local"));
            JsonNode function = body.path("tools").get(0).path("function");
            assertEquals("lookup_fixture", function.path("name").asText());
            assertEquals("value", function.path("parameters").path("required").get(0).asText());
            assertEquals("example argument", function.path("parameters").path("properties")
                    .path("value").path("description").asText());
        }
        assertTrue(events.stream().allMatch(event -> event instanceof AgentEvent.RoundStart
                || event instanceof AgentEvent.RoundEnd || event instanceof AgentEvent.Complete));
        assertNull(((AgentEvent.Complete) events.get(2)).result().content());

        Agent budgetOnly = Agent.builder(model, registry).callback(agentCallback)
                .tokenBudget(TokenBudget.of(50, (active, messages, tools, streaming) -> 1)).build();
        assertEquals(REFERENCE, budgetOnly.run("budget only").content());
        assertEquals(30, requests.get(2).path("max_completion_tokens").asInt());
        assertEquals(REFERENCE, model.chat(List.of(Message.user("legacy"))).content());
        assertEquals(30, requests.get(3).path("max_completion_tokens").asInt());
        assertEquals(1, agentCallback.starts.get());
        assertEquals(1, agentCallback.completes.get());
        assertEquals(2, provider.starts.get());
        assertEquals(2, provider.completes.get());

        model.maxCompletionTokens(null);
        assertEquals(REFERENCE, budgetOnly.run("unconfigured cap").content());
        assertEquals(50, requests.get(4).path("max_completion_tokens").asInt());
        assertEquals(REFERENCE, model.chat(List.of(Message.user("still unconfigured"))).content());
        assertFalse(requests.get(5).has("max_completion_tokens"));

        model.maxCompletionTokens(0);
        assertEquals(AgentContextException.Code.INVALID_TOKEN_BUDGET, assertThrows(AgentContextException.class,
                () -> budgetOnly.run("invalid existing cap")).code());
        assertEquals(6, requests.size());
    }

    @Test
    public void subclassesThatChangeTheWireRequestMustOptInToAdvancedExecution() {
        String appended = "unaccounted extension ".repeat(100);
        OpenAICompatibleLLM extension = new OpenAICompatibleLLM(
                "http://127.0.0.1:" + server.getAddress().getPort() + "/v1", "fixture", "fixture") {
            @Override
            protected void applyAdditionalParams(ChatCompletionCreateParams.Builder builder, OutputFormat format) {
                super.applyAdditionalParams(builder, format);
                builder.addUserMessage(appended);
            }
        };
        extension.contextWindow(100);
        Agent budgeted = Agent.builder(extension, new ToolRegistry()).tokenBudget(TokenBudget.of(10)).build();
        assertEquals(AgentContextException.Code.MODEL_REQUEST_UNSUPPORTED,
                assertThrows(AgentContextException.class, () -> budgeted.run("request")).code());
        assertEquals(AgentContextException.Code.MODEL_REQUEST_UNSUPPORTED,
                assertThrows(AgentContextException.class, () -> budgeted.run("request", event -> {})).code());
        assertTrue(requests.isEmpty());

        assertEquals(REFERENCE, Agent.builder(extension, new ToolRegistry()).build().run("legacy request").content());
        assertTrue(requests.get(0).path("messages").toString().contains(appended));
    }

    @Test
    public void checksCancellationAfterAdapterPreparationForBothTransports() {
        for (boolean streaming : new boolean[]{false, true}) {
            AtomicBoolean cancelled = new AtomicBoolean();
            OpenAICompatibleLLM extension = new OpenAICompatibleLLM(endpoint(), "fixture", "fixture") {
                @Override
                public boolean supportsAgentRequestOptions() {
                    return true;
                }

                @Override
                protected void applyAdditionalParams(ChatCompletionCreateParams.Builder builder, OutputFormat format) {
                    super.applyAdditionalParams(builder, format);
                    assertFalse(cancelled.getAndSet(true));
                }
            };
            AgentRequestOptions options = AgentRequestOptions.of(10, true, cancelled::get);
            AgentContextException failure = assertThrows(AgentContextException.class, () -> extension.executeAgentRequest(
                    List.of(Message.user("fixture request")), List.of(), options, streaming ? chunk -> {} : null));
            assertTrue(cancelled.get());
            assertEquals(AgentContextException.Code.RUN_CANCELLED, failure.code());
            assertTrue(requests.isEmpty());
        }
    }

    @Test
    public void parentAbortCancelsAnOptedInChildInsideTheAdapterBeforeTheSdkSend() {
        CountDownLatch childInSecondHook = new CountDownLatch(1);
        CountDownLatch releaseHook = new CountDownLatch(1);
        CountDownLatch workerExited = new CountDownLatch(1);
        AtomicInteger childPreparations = new AtomicInteger();
        ExecutorService background = Executors.newSingleThreadExecutor(task -> new Thread(() -> {
            try {
                task.run();
            } finally {
                workerExited.countDown();
            }
        }, "wire-cancellation-fixture"));
        OpenAICompatibleLLM child = new OpenAICompatibleLLM(endpoint(), "fixture", "fixture") {
            @Override
            public boolean supportsAgentRequestOptions() {
                return true;
            }

            @Override
            protected void applyAdditionalParams(ChatCompletionCreateParams.Builder builder, OutputFormat format) {
                super.applyAdditionalParams(builder, format);
                if (childPreparations.incrementAndGet() == 2) {
                    childInSecondHook.countDown();
                    await(releaseHook);
                }
            }
        };
        child.contextWindow(100);
        LLM parent = new OpenAICompatibleLLM(endpoint(), "fixture", "fixture") {
            @Override
            public boolean supportsAgentRequestOptions() {
                return true;
            }

            @Override
            public ChatResult executeAgentRequest(List<Message> messages, List<Tool> tools, AgentRequestOptions options,
                                                  Consumer<ChatChunk> chunks) {
                options.checkActive();
                return new ChatResult("", null, List.of(new ToolCall("spawn", "fixture_child",
                        "{\"task\":\"" + CANCEL_TASK + "\",\"run_in_background\":true}")));
            }
        }.contextWindow(100);
        ToolRegistry childTools = new ToolRegistry().register("cancel_fixture_tool", "fixture")
                .handle(args -> TOOL_RESULT);
        ToolRegistry tools = new ToolRegistry().registerSubAgent("fixture_child", "fixture")
                .systemPrompt("child system").llm(child).toolRegistry(childTools).inheritContextSnapshot(true).build();
        Agent agent = Agent.builder(parent, tools).backgroundExecutor(background)
                .contextProvider(ctx -> ContextSnapshot.of("", List.of(REFERENCE)))
                .tokenBudget(TokenBudget.of(10, (active, messages, definitions, streaming) -> {
                    if (active == parent && messages.stream().anyMatch(msg -> "spawn".equals(msg.toolCallId()))) {
                        await(childInSecondHook);
                        return 91;
                    }
                    return 1;
                })).build();
        try {
            assertEquals(AgentContextException.Code.INPUT_TOKEN_BUDGET_EXCEEDED, assertThrows(AgentContextException.class,
                    () -> agent.runWithContext(context(), "parent request")).code());
            assertEquals(2, childPreparations.get());
            assertEquals(1, requests.size());
            assertTrue(requests.get(0).path("messages").toString().contains(REFERENCE));
            releaseHook.countDown();
            await(workerExited);
            assertEquals(1, requests.size());
        } finally {
            releaseHook.countDown();
            background.shutdownNow();
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue("synthetic test rendezvous timed out", latch.await(8, TimeUnit.SECONDS));
        } catch (InterruptedException error) {
            Thread.currentThread().interrupt();
            throw new AssertionError(error);
        }
    }

    private String endpoint() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    @Test
    public void sdkErrorCannotReachEitherCallbackTraceOrPublicError() {
        InMemoryTraceStore trace = new InMemoryTraceStore();
        Agent agent = Agent.builder(model, new ToolRegistry()).trace(trace).callback(agentCallback)
                .contextProvider(ctx -> ContextSnapshot.of("trusted", List.of(REFERENCE))).build();
        for (boolean streaming : new boolean[]{false, true}) {
            List<AgentEvent> events = new ArrayList<>();
            AgentContextException failure = assertThrows(AgentContextException.class, () -> {
                if (streaming) {
                    agent.runWithContext(context(), "force fixture failure", events::add);
                } else {
                    agent.runWithContext(context(), "force fixture failure");
                }
            });
            assertEquals(AgentContextException.Code.MODEL_REQUEST_FAILED, failure.code());
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains(REFERENCE));
            assertFalse(trace.getTrace(TraceRuntimeIds.find(failure).orElseThrow()).orElseThrow().toJson()
                    .contains(REFERENCE));
            assertEquals(streaming ? 1 : 0, events.stream().filter(AgentEvent.AgentError.class::isInstance).count());
            assertFalse(events.stream().anyMatch(AgentEvent.Complete.class::isInstance));
        }
        assertEquals(2, requests.size());
        assertEquals(0, provider.total());
        assertEquals(0, agentCallback.total());
    }

    private static AgentRunContext context() {
        return AgentRunContext.builder().identity(AgentRunContext.RunIdentity.builder()
                .userId("wire-fixture").sessionId("test").build()).policy(ToolAuthorizationPolicy.allowAll()).build();
    }

    private static final class CountingCallback implements ChainCallback {
        final AtomicInteger starts = new AtomicInteger();
        final AtomicInteger completes = new AtomicInteger();
        final AtomicInteger errors = new AtomicInteger();

        @Override public void onLlmStart(LlmStartEvent event) { starts.incrementAndGet(); }
        @Override public void onLlmComplete(LlmCompleteEvent event) { completes.incrementAndGet(); }
        @Override public void onLlmError(LlmErrorEvent event) { errors.incrementAndGet(); }

        int total() {
            return starts.get() + completes.get() + errors.get();
        }
    }
}
