package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.jtokkit.JtokkitTokenEstimator;
import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.openai.OpenAICompatibleModel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class ProviderBudgetTest {
    private record Query(String query) {}

    private static RunRequest.Builder input() {
        return RunRequest.builder().identity(new RunIdentity("tenant", "alice")).sessionId("home").input("test");
    }

    private static OpenAICompatibleModel model(ChatEndpoint server, ModelCapabilities capabilities) {
        return OpenAICompatibleModel.builder().endpoint(server.url()).apiKey("fixture").model("gpt-4")
                .capabilities(capabilities).build();
    }

    @Test
    void bothTransportsRequireOptInForMeasuredInputAndAllowOrdinaryCalls() throws IOException {
        var seen = new AtomicInteger();
        try (var server = new ChatEndpoint(false);
             var model = model(server, ModelCapabilities.of(100, 30, STREAMING));
             var limited = AgentRuntime.builder().tokenBudget(TokenBudget.reserveOutput(10,
                     (active, settings, r, s) -> seen.incrementAndGet())).build();
             var plain = AgentRuntime.builder().build()) {
            var spec = AgentSpec.builder().name("bot").model(model).build();
            var stream = input().onText(ignored -> {}).build();
            for (var request : List.of(input().build(), stream)) {
                var result = limited.run(spec, request);
                assertEquals(Optional.of(RunFailure.MODEL_INPUT_UNMEASURABLE), result.failure());
            }
            assertEquals(0, seen.get());
            assertTrue(server.requests().isEmpty());
            assertEquals("answer", plain.run(spec, input().build()).output());
            assertEquals("answer", plain.run(spec, stream).output());
            assertEquals(2, server.requests().size());
        }
    }

    @Test
    void literalSpecialTokensInUserAndReferenceTextAreCountedAsDataInBothTransports() throws IOException {
        var literal = "ordinary text with <|endoftext|> and <|fim_prefix|>";
        var measured = new ArrayList<ModelRequest>();
        var dynamic = JtokkitTokenEstimator.forActiveModel();
        var fixed = JtokkitTokenEstimator.ofEncoding("cl100k_base");
        try (var server = new ChatEndpoint(false);
             var model = model(server, ModelCapabilities.of(300, 40, STREAMING, PRIVATE_CONTEXT, MEASURABLE_INPUT));
             var app = AgentRuntime.builder().contextProvider(ctx -> ContextSnapshot.of("platform", List.of(literal)))
                     .tokenBudget(TokenBudget.reserveOutput(10, (active, settings, r, streaming) -> {
                         measured.add(r);
                         return dynamic.estimate(active, settings, r, streaming);
                     })).build()) {
            var agent = AgentSpec.builder().name("bot").model(model).build();
            for (boolean stream : List.of(false, true)) {
                var request = input().input(stream ? "question" : literal);
                if (stream) {
                    request.onText(ignored -> {});
                }
                var result = app.run(agent, request.build());
                assertEquals("answer", result.output());
                var prepared = measured.getLast();
                var estimate = result.estimates().getFirst();
                assertEquals(fixed.estimate(model, model.config(), prepared, stream), estimate.inputTokens());
                assertEquals(290, estimate.inputLimitTokens());
                assertTrue(estimate.fits());
                assertTrue(prepared.privateContext());
                var body = server.requests().getLast();
                assertEquals(10, body.path("max_completion_tokens").asInt());
                assertEquals(stream, body.path("stream").asBoolean());
                var wire = body.path("messages");
                assertEquals(prepared.messages().size(), wire.size());
                for (int i = 0; i < wire.size(); i++) {
                    assertEquals(prepared.messages().get(i).text(), wire.get(i).path("content").asText());
                }
                assertTrue(wire.get(1).path("content").asText().contains(literal));
            }
            assertEquals(2, measured.size());
            assertEquals(2, server.requests().size());
        }
    }

    @Test
    void schemaContentAndPairedFunctionFieldsContributeWithoutMutableAliases() throws IOException {
        var estimator = JtokkitTokenEstimator.defaults();
        var longText = "繁體資料 token 123 ".repeat(50);
        var choices = new ArrayList<>(List.of(longText));
        var parameters = Map.<String, Object>of("type", "object", "properties",
                Map.of("query", Map.of("type", "string", "enum", choices)));
        var tool = new ToolSchema("lookup", "function", new JsonSchema(parameters));
        var original = ModelRequest.user("question").toBuilder().tools(List.of(tool)).build();
        try (var server = new ChatEndpoint(false);
             var model = model(server, ModelCapabilities.of(8192, 50, TOOLS, MEASURABLE_INPUT))) {
            var prepared = model.prepare(original);
            long count = estimator.estimate(model, model.config(), prepared, false);
            choices.clear();
            assertEquals(count, estimator.estimate(model, model.config(), prepared, false));
            assertTrue(count > estimator.estimate(model, model.config(), ModelRequest.user("question"), false) + 100);
            var parts = Message.user(new TextPart("question"), new TextPart(longText));
            var call = Message.assistant("", List.of(new ToolCall("id", "lookup", "{}")));
            var pair = List.of(Message.user("question"), call, Message.toolResult("id", "reply"));
            long small = estimator.countMessages(pair);
            for (var larger : List.of(List.of(parts, call, Message.toolResult("id", "reply")),
                    List.of(Message.user("question"), Message.assistant("", List.of(new ToolCall(longText, "lookup", "{}"))),
                            Message.toolResult(longText, "reply")),
                    List.of(Message.user("question"), Message.assistant("", List.of(new ToolCall("id", longText, longText))),
                            Message.toolResult("id", longText)))) {
                assertTrue(estimator.countMessages(larger) > small + 100);
            }
            assertEquals("answer", model.generate(prepared).text());
            var function = server.requests().getFirst().path("tools").get(0).path("function");
            assertEquals(longText, function.path("parameters").path("properties").path("query")
                    .path("enum").get(0).asText());
        }
    }

    @Test
    void realEstimatorBlocksLargeSchemaAndUnmeasurableImagesBeforeTheHttpLayer() throws IOException {
        var handlers = new AtomicInteger();
        var read = Tool.define("lookup", "sensitive-schema".repeat(150), Query.class, String.class, (host, args) -> {
            handlers.incrementAndGet();
            return "unexpected";
        });
        var budget = TokenBudget.reserveOutput(10, JtokkitTokenEstimator.forActiveModel());
        try (var server = new ChatEndpoint(false);
             var model = model(server, ModelCapabilities.of(110, 40, IMAGES, TOOLS, STREAMING, MEASURABLE_INPUT));
             var app = AgentRuntime.builder().tokenBudget(budget).authorization(access -> true).build();
             var denied = AgentRuntime.builder().tokenBudget(budget).build()) {
            var spec = AgentSpec.builder().name("bot").model(model).tools(read).build();
            for (boolean stream : List.of(true, false)) {
                var input = input();
                if (stream) {
                    input.onText(ignored -> {});
                }
                var result = app.run(spec, input.build());
                assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
                assertTrue(result.estimates().getFirst().inputTokens() > 100);
                var image = new ImageUrlPart(URI.create("https://example.invalid/private"));
                var failed = denied.run(spec, input.input(Message.user(image)).build());
                assertEquals(Optional.of(RunFailure.TOKEN_ESTIMATE_FAILED), failed.failure());
            }
            assertEquals(0, handlers.get());
            assertTrue(server.requests().isEmpty());
            assertEquals("answer", denied.run(spec, input().build()).output());
            assertEquals(1, server.requests().size());
            assertFalse(server.requests().getFirst().has("tools"));
        }
    }

    @Test
    void encodingUsesThePreparedConfigurationEvenIfTheModelChangesDuringEstimation() {
        String text = "繁體资料 token 123 ".repeat(50);
        var messages = List.of(Message.user(text));
        long cl = JtokkitTokenEstimator.ofModel("gpt-4").countMessages(messages);
        long o = JtokkitTokenEstimator.ofModel("gpt-4o").countMessages(messages);
        assertNotEquals(cl, o);
        var dynamic = JtokkitTokenEstimator.forActiveModel();
        for (boolean stream : List.of(false, true)) {
            long overhead = stream ? 16 : 12;
            long limit = Math.min(cl, o) + overhead;
            var caps = ModelCapabilities.of(limit + 8, 8, MEASURABLE_INPUT, STREAMING);
            var actual = new ModelConfig(cl > o ? "gpt-4" : "gpt-4o", caps);
            var transientConfig = new ModelConfig(cl > o ? "gpt-4o" : "gpt-4", caps);
            var sends = new AtomicInteger();
            var reads = new AtomicInteger();
            var estimating = new AtomicBoolean();
            var model = new ChatModel() {
                @Override public ModelCapabilities capabilities() {
                    return caps;
                }

                @Override public ModelConfig config() {
                    if (estimating.get()) {
                        reads.incrementAndGet();
                        return transientConfig;
                    }
                    return actual;
                }

                @Override public ModelRequest prepare(ModelRequest request) {
                    return request;
                }

                @Override public ModelResponse generate(ModelRequest request) {
                    sends.incrementAndGet();
                    return ModelResponse.text("oversize");
                }

                @Override public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> sink) {
                    return generate(request);
                }
            };
            var budget = TokenBudget.reserveOutput(8, (active, settings, r, streaming) -> {
                assertSame(model, active);
                assertSame(actual, settings);
                estimating.set(true);
                try {
                    return dynamic.estimate(active, settings, r, streaming);
                } finally {
                    estimating.set(false);
                }
            });
            var spec = AgentSpec.builder().name("bot").model(model).build();
            try (var runtime = AgentRuntime.builder().tokenBudget(budget).build()) {
                var request = input().input(text);
                if (stream) {
                    request.onText(ignored -> {});
                }
                var result = runtime.run(spec, request.build());
                assertEquals(0, sends.get());
                assertEquals(0, reads.get());
                assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
                assertEquals(List.of(new TokenEstimate(1, Math.max(cl, o) + overhead, limit, 8, 8)),
                        result.estimates());
            }
        }
    }
}
