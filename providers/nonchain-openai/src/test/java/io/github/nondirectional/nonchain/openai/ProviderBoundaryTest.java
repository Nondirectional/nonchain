package io.github.nondirectional.nonchain.openai;

import com.openai.client.OpenAIClient;
import com.openai.client.okhttp.OpenAIOkHttpClient;
import io.github.nondirectional.nonchain.model.JsonSchema;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.ToolSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.io.IOException;
import java.lang.reflect.Proxy;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class ProviderBoundaryTest {
    @Test
    void dashScopeExplicitlyDisablesThinkingAndEncodesResponseSchema() throws IOException {
        try (var server = new LocalEndpoint();
             var model = OpenAICompatibleModel.builder().model("qwen").dialect(OpenAIDialect.DASHSCOPE)
                     .endpoint(server.baseUrl()).capabilities(ModelCapabilities.unknown(STRUCTURED_OUTPUT)).build()) {
            server.json(ProviderRequestTest.ANSWER);
            var request = ModelRequest.user("2+2").toBuilder()
                    .outputSchema(new JsonSchema(Map.of("type", "object", "additionalProperties", false))).build();
            model.generate(request);
            var body = server.requests().getFirst().body();
            assertTrue(body.required("enable_thinking").isBoolean());
            assertFalse(body.required("enable_thinking").booleanValue());
            assertEquals("json_schema", body.at("/response_format/type").textValue());
            assertTrue(body.at("/response_format/json_schema/strict").booleanValue());
            assertEquals("object", body.at("/response_format/json_schema/schema/type").textValue());
            assertFalse(body.at("/response_format/json_schema/schema/additionalProperties").asBoolean(true));
        }
    }

    @Test
    void explicitNullConstraintsSurviveBothSchemaConversions() throws IOException {
        var onlyNull = Collections.singletonMap("const", null);
        var schema = new JsonSchema(Map.of("type", "object", "properties",
                Map.of("x", onlyNull, "y", Map.of("anyOf", List.of(onlyNull, Map.of("type", "string"))))));
        var request = ModelRequest.user("x").toBuilder().outputSchema(schema)
                .tools(List.of(new ToolSchema("f", "fixture", schema))).build();
        try (var server = new LocalEndpoint();
             var model = OpenAICompatibleModel.builder().model("m").endpoint(server.baseUrl())
                     .capabilities(ModelCapabilities.unknown(TOOLS, STRUCTURED_OUTPUT)).build()) {
            server.json(ProviderRequestTest.ANSWER);
            model.generate(request);
            var body = server.requests().getFirst().body();
            for (var path : List.of("/tools/0/function/parameters", "/response_format/json_schema/schema")) {
                assertTrue(body.at(path + "/properties/x/const").isNull());
                assertTrue(body.at(path + "/properties/y/anyOf/0/const").isNull());
                assertEquals("string", body.at(path + "/properties/y/anyOf/1/type").textValue());
            }
        }
    }

    @Test
    void privateRequestsBypassContentObserversInBothModes() throws IOException {
        var sent = new ArrayList<ModelRequest>();
        var received = new ArrayList<ModelResponse>();
        try (var server = new LocalEndpoint();
             var model = OpenAICompatibleModel.builder().endpoint(server.baseUrl()).model("m")
                     .onRequest(sent::add).onResponse(received::add).build()) {
            server.json(ProviderRequestTest.ANSWER);
            server.stream(ProviderRequestTest.CHUNK);
            server.json(ProviderRequestTest.ANSWER);
            var privateRequest = ModelRequest.user("secret").toBuilder().privateContext(true).build();
            assertEquals("4", model.generate(privateRequest).text());
            assertEquals("4", model.stream(privateRequest, ignored -> {}).text());
            assertTrue(sent.isEmpty());
            assertTrue(received.isEmpty());
            assertEquals("4", model.chat("public"));
            assertEquals(1, sent.size());
            assertEquals("public", sent.getFirst().messages().getFirst().text());
            assertEquals(1, received.size());
        }
    }

    @Test
    void sdkErrorsAreSafeAndHaveNoAutomaticRetry() throws IOException {
        try (var server = new LocalEndpoint();
             var model = OpenAICompatibleModel.builder().endpoint(server.baseUrl()).apiKey("secret-key")
                     .model("m").build()) {
            for (int status : new int[]{401, 403, 429, 500}) {
                server.json(status, "{\"error\":{\"message\":\"private-input secret-key raw-body\"}}");
                var failure = assertThrows(ProviderException.class, () -> model.chat("private-input"));
                assertEquals(status, failure.httpStatus().orElseThrow());
                var expected = status == 429 ? ProviderException.Kind.RATE_LIMIT
                        : status == 500 ? ProviderException.Kind.HTTP : ProviderException.Kind.AUTHENTICATION;
                assertEquals(expected, failure.kind());
                assertRedacted(failure);
            }
            server.json(401, "{\"error\":{\"message\":\"secret-key\"}}");
            var failure = assertThrows(ProviderException.class,
                    () -> model.stream(ModelRequest.user("private-input"), ignored -> fail()));
            assertEquals(ProviderException.Kind.AUTHENTICATION, failure.kind());
            assertRedacted(failure);
            assertEquals(5, server.requests().size());
        }
    }

    @Test
    void ownedClientsNeverReplayPostsOrFollowRedirects() throws IOException {
        try (var origin = new LocalEndpoint();
             var target = new LocalEndpoint();
             var model = OpenAICompatibleModel.builder().endpoint(origin.baseUrl()).model("m").build();
             var vectors = new OpenAICompatibleEmbeddingModel(origin.baseUrl(), null, "v", null);
             var reranker = new OpenAICompatibleReranker(origin.baseUrl(), null, "r")) {
            var request = ModelRequest.user("private-input").toBuilder().privateContext(true).build();
            var calls = List.<Executable>of(
                    () -> model.generate(request),
                    () -> model.stream(request, ignored -> fail()),
                    () -> vectors.embed("private-input"),
                    () -> reranker.score("private-input", List.of("doc"), 1));
            for (int status : new int[]{503, 307, 308, 302, 301, 303, 408, 429}) {
                for (var call : calls) {
                    int before = origin.requests().size();
                    var headers = status >= 400 ? Map.of("Retry-After", "0") : Map.of("Location", target.baseUrl());
                    origin.json(status, "{\"error\":{\"message\":\"raw-body\"}}", headers);
                    var failure = assertThrows(ProviderException.class, call);
                    assertRedacted(failure);
                    assertEquals(status, failure.httpStatus().orElseThrow());
                    assertEquals(before + 1, origin.requests().size());
                    assertTrue(target.requests().isEmpty());
                }
            }
        }
    }

    @Test
    void rejectsMalformedOrEmptyResponsesWithoutExposingTheBody() throws IOException {
        try (var server = new LocalEndpoint();
             var model = OpenAICompatibleModel.builder().endpoint(server.baseUrl()).model("m").build()) {
            server.json("{\"choices\":[],\"extra\":\"secret-key\"}");
            server.json("raw-body");
            for (int i = 0; i < 2; i++) {
                assertRedacted(assertThrows(ProviderException.class, () -> model.chat("private-input")));
            }
            server.json(ProviderRequestTest.ANSWER.replace("\"stop\"", "\"length\""));
            assertEquals(StopReason.LENGTH, model.generate(ModelRequest.user("hi")).stopReason());
        }
    }

    @Test
    void serviceLookupErrorsFromCustomClientsStayInsideTheSdkBoundary() {
        var client = (OpenAIClient) Proxy.newProxyInstance(OpenAIClient.class.getClassLoader(),
                new Class<?>[]{OpenAIClient.class}, (proxy, method, arguments) -> {
                    throw new IllegalStateException("secret-key raw-body");
                });
        try (var chat = OpenAICompatibleModel.builder().client(client).model("m").build();
             var vectors = new OpenAICompatibleEmbeddingModel(client, "v", null)) {
            assertRedacted(assertThrows(ProviderException.class, () -> chat.chat("private-input")));
            assertRedacted(assertThrows(ProviderException.class,
                    () -> chat.stream(ModelRequest.user("private-input"), ignored -> fail())));
            assertRedacted(assertThrows(ProviderException.class, () -> vectors.embed("private-input")));
        }
    }

    @Test
    void closingWrapperNeverClosesBorrowedSdkClient() throws IOException {
        try (var server = new LocalEndpoint()) {
            var client = OpenAIOkHttpClient.builder().baseUrl(server.baseUrl()).apiKey("local").maxRetries(0).build();
            try {
                server.json(ProviderRequestTest.ANSWER);
                var first = OpenAICompatibleModel.builder().client(client).model("first").build();
                first.close();
                first.close();
                assertThrows(IllegalStateException.class, () -> first.chat("not sent"));
                try (var second = OpenAICompatibleModel.builder().client(client).model("second").build()) {
                    assertEquals("4", second.chat("2+2"));
                }
                assertEquals(1, server.requests().size());
                assertThrows(IllegalArgumentException.class, () -> OpenAICompatibleModel.builder()
                        .client(client).apiKey("other").model("conflicting").build());
            } finally {
                client.close();
            }
        }
    }

    static void assertRedacted(ProviderException failure) {
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
        assertFalse(failure.toString().contains("secret-key"));
        assertFalse(failure.toString().contains("raw-body"));
        assertFalse(failure.toString().contains("private-input"));
    }
}
