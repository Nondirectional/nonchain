package io.github.nondirectional.nonchain.openai;

import io.github.nondirectional.nonchain.model.RerankModel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RerankTransportTest {
    @Test
    void rejectsInvalidEndpointNameAndCredentialsWithoutDisclosure() {
        for (var invalid : Arrays.asList(null, "", " ", "file:///tmp", "http://user:secret-key@example.org/",
                "https://example.org/?key=secret-key", "http://bad host/secret-key")) {
            var error = assertThrows(IllegalArgumentException.class,
                    () -> new OpenAICompatibleReranker(invalid, null, "model"));
            assertNull(error.getCause());
            assertFalse(error.toString().contains("secret-key"));
        }
        for (var invalid : Arrays.asList(null, "", " ")) {
            assertThrows(IllegalArgumentException.class,
                    () -> new OpenAICompatibleReranker("https://example.org", null, invalid));
        }
        assertThrows(IllegalArgumentException.class,
                () -> new OpenAICompatibleReranker("https://example.org", "secret-key\n", "model"));
    }

    @Test
    void sendsEscapedTextAndKeepsServiceRankingWithoutDocumentTypes() throws IOException {
        try (var server = new LocalEndpoint();
             var model = new OpenAICompatibleReranker(server.baseUrl() + "///", "fixture", "ranker")) {
            String query = "match \"one\"\n\t\\";
            var docs = List.of("第一段\n", "b", "\"三\"\\");
            server.json("""
                    {"results": [ {"index":2, "relevance_score":0.91}, {"index":0,"relevance_score":0.75} ]}
                    """);
            var scores = model.score(query, docs, 2);
            assertEquals(List.of(new RerankModel.Score(2, 0.91), new RerankModel.Score(0, 0.75)), scores);
            assertThrows(UnsupportedOperationException.class, scores::clear);
            var sent = server.requests().getFirst();
            assertEquals("/v1/rerank", sent.path());
            assertEquals("Bearer fixture", sent.authorization());
            assertEquals("ranker", sent.body().required("model").textValue());
            assertEquals(query, sent.body().required("query").textValue());
            assertEquals(2, sent.body().required("top_n").intValue());
            for (int i = 0; i < docs.size(); i++) {
                assertEquals(docs.get(i), sent.body().at("/documents/" + i).textValue());
            }
        }
    }

    @Test
    void emptyInputDoesNotSendAndWholeBatchOmitsTopN() throws IOException {
        try (var server = new LocalEndpoint();
             var model = new OpenAICompatibleReranker(server.baseUrl(), null, "ranker")) {
            assertThrows(IllegalArgumentException.class, () -> model.score(" ", List.of("a"), 1));
            assertTrue(model.score("query", List.of(), 1).isEmpty());
            assertEquals(0, server.requests().size());
            for (int n : new int[]{-1, 0, 2, 3}) {
                server.json("{\"results\":[]}");
                assertTrue(model.score("q", List.of("x", "y"), n).isEmpty());
                var last = server.requests().getLast();
                assertNull(last.authorization());
                assertFalse(last.body().has("top_n"));
            }
        }
    }

    @Test
    void malformedAndErrorResponsesNeverExposeRawBody() throws IOException {
        try (var server = new LocalEndpoint();
             var model = new OpenAICompatibleReranker(server.baseUrl(), "secret-key", "ranker")) {
            for (var body : List.of("", "{}", "raw-body", "{\"results\":null}", "{\"results\":[{}]}",
                    "{\"results\":[]}{}", "{\"results\":[{\"index\":0,\"relevance_score\":\"secret-key\"}]}")) {
                server.json(body);
                var e = assertThrows(ProviderException.class, () -> model.score("private-input", List.of("a"), 1));
                assertEquals(ProviderException.Kind.PROTOCOL, e.kind());
                ProviderBoundaryTest.assertRedacted(e);
            }
            server.json(401, "raw-body secret-key");
            var e = assertThrows(ProviderException.class, () -> model.score("private-input", List.of("a"), 1));
            assertEquals(ProviderException.Kind.AUTHENTICATION, e.kind());
            ProviderBoundaryTest.assertRedacted(e);
        }
    }
}
