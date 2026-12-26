package io.github.nondirectional.nonchain.openai;

import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class ProviderRequestTest {
    static final String ANSWER = """
            {"id":"one","object":"chat.completion","choices":[{"index":0,
             "message":{"role":"assistant","content":"4"},"finish_reason":"stop"}]}
            """;
    static final String CHUNK = """
            {"id":"two","object":"chat.completion.chunk","choices":[{"index":0,"delta":{"content":"4"},"finish_reason":"stop"}]}
            """;

    private static ModelRequest multimodalRequest() {
        var schema = new JsonSchema(Map.of("type", "object", "properties",
                Map.of("city", Map.of("type", "string")), "required", List.of("city")));
        return ModelRequest.builder()
                .messages(List.of(Message.system("role"),
                        Message.user(new TextPart("color"), ImagePart.of("image/png", new byte[]{1, 2}),
                                new ImageUrlPart(URI.create("https://example.org/image"))),
                        Message.assistant("", List.of(new ToolCall("a", "weather", "{}"))),
                        Message.system("next"), Message.toolResult("a", "22")))
                .tools(List.of(new ToolSchema("weather", "query", schema)))
                .temperature(0.0).maxOutputTokens(32).build();
    }

    @Test
    void allDialectsEncodeMultimodalToolsAndDecodeEquivalentStreams() throws IOException {
        for (var dialect : OpenAIDialect.values()) {
            try (var server = new LocalEndpoint()) {
                var builder = OpenAICompatibleModel.builder().endpoint(server.baseUrl() + "/").apiKey("fixture")
                        .model("m").dialect(dialect).thinking(true).thinkingBudget(8)
                        .temperature(0.8).maxOutputTokens(64).topP(0.9)
                        .capabilities(ModelCapabilities.of(8192, 4096, STREAMING, TOOLS, IMAGES));
                if (dialect == OpenAIDialect.DASHSCOPE) {
                    builder.topK(4);
                }
                String field = dialect == OpenAIDialect.VLLM ? "reasoning" : "reasoning_content";
                server.json("""
                        {"choices":[{"index":0,"message":{"role":"assistant","content":"蓝色","%s":"t"},
                        "finish_reason":"stop"}],"usage":{"prompt_tokens":72,"completion_tokens":2,"total_tokens":74}}
                        """.formatted(field));
                server.stream("""
                        {"choices":[{"index":0,"delta":{"content":"蓝","%s":"t"},"finish_reason":null}]}
                        """.formatted(field), """
                        {"choices":[{"index":0,"delta":{"content":"色"},"finish_reason":"stop"}]}
                        """, """
                        {"choices":[],"usage":{"prompt_tokens":72,"completion_tokens":2,"total_tokens":74}}
                        """);
                server.json(ANSWER);
                var request = multimodalRequest();
                try (var model = builder.build()) {
                    var first = model.generate(request);
                    var deltas = new ArrayList<ModelDelta>();
                    assertEquals(first, model.stream(request, deltas::add));
                    assertEquals("蓝色", first.text());
                    assertEquals("t", first.thinking());
                    assertEquals(new TokenUsage(72, 2), first.usage().orElseThrow());
                    assertEquals(List.of(new ModelDelta.Text("蓝"), new ModelDelta.Thinking("t"),
                            new ModelDelta.Text("色"), new ModelDelta.Finished(StopReason.STOP)), deltas);
                    assertEquals("4", model.chat("2+2"));
                }
                assertEquals(3, server.requests().size());
                var defaults = server.requests().getLast().body();
                assertEquals(64, defaults.required("max_completion_tokens").intValue());
                assertEquals(0.8, defaults.required("temperature").doubleValue());
                assertEquals("2+2", defaults.at("/messages/0/content").textValue());
                for (int index = 0; index < 2; index++) {
                    var wire = server.requests().get(index);
                    var body = wire.body();
                    assertEquals("/v1/chat/completions", wire.path());
                    assertEquals("Bearer fixture", wire.authorization());
                    assertEquals("m", body.required("model").textValue());
                    assertEquals(32, body.required("max_completion_tokens").intValue());
                    assertEquals(0.0, body.required("temperature").doubleValue());
                    assertEquals(0.9, body.required("top_p").doubleValue());
                    assertEquals("color", body.at("/messages/1/content/0/text").textValue());
                    assertEquals("data:image/png;base64,AQI=", body.at("/messages/1/content/1/image_url/url").textValue());
                    assertEquals("https://example.org/image", body.at("/messages/1/content/2/image_url/url").textValue());
                    assertEquals("a", body.at("/messages/2/tool_calls/0/id").textValue());
                    assertEquals("a", body.at("/messages/3/tool_call_id").textValue());
                    assertEquals("user", body.at("/messages/4/role").textValue());
                    assertEquals("weather", body.at("/tools/0/function/name").textValue());
                    assertEquals("string", body.at("/tools/0/function/parameters/properties/city/type").textValue());
                    assertEquals(index == 1, body.path("stream").asBoolean(false));
                    assertEquals(index == 1, body.at("/stream_options/include_usage").asBoolean(false));
                    if (dialect == OpenAIDialect.VLLM) {
                        assertTrue(body.at("/chat_template_kwargs/enable_thinking").booleanValue());
                        assertEquals(8, body.required("thinking_token_budget").intValue());
                        assertFalse(body.has("enable_thinking"));
                    } else {
                        assertTrue(body.required("enable_thinking").booleanValue());
                        assertEquals(8, body.required("thinking_budget").intValue());
                        assertFalse(body.has("chat_template_kwargs"));
                    }
                    if (dialect == OpenAIDialect.DASHSCOPE) {
                        assertEquals(4, body.required("top_k").intValue());
                    } else {
                        assertFalse(body.has("top_k"));
                    }
                }
            }
        }
    }

    @Test
    void cancellationAfterEncodingPreventsBothTransports() throws IOException {
        var cancelled = new AtomicBoolean();
        var prepared = new AtomicInteger();
        try (var server = new LocalEndpoint();
             var model = OpenAICompatibleModel.builder().endpoint(server.baseUrl()).model("m")
                     .onRequest(ignored -> {
                         prepared.incrementAndGet();
                         cancelled.set(true);
                     }).build()) {
            var request = ModelRequest.user("hi").toBuilder().cancellation(cancelled::get).build();
            assertThrows(CancellationException.class, () -> model.generate(request));
            cancelled.set(false);
            assertThrows(CancellationException.class, () -> model.stream(request, delta -> fail()));
            assertEquals(2, prepared.get());
            assertTrue(server.requests().isEmpty());
        }
    }
}
