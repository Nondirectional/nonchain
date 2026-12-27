package io.github.nondirectional.nonchain.examples;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpServer;
import io.github.nondirectional.nonchain.openai.OpenAICompatibleReranker;
import io.github.nondirectional.nonchain.rag.ChunkRef;
import io.github.nondirectional.nonchain.rag.DocumentVersion;
import io.github.nondirectional.nonchain.rag.IndexEntry;
import io.github.nondirectional.nonchain.rag.KnowledgeScope;
import io.github.nondirectional.nonchain.rag.Reranker;
import io.github.nondirectional.nonchain.rag.SearchResult;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;

import static org.junit.jupiter.api.Assertions.*;

class RerankMappingTest {
    private final ObjectMapper mapper = new ObjectMapper();
    private final DocumentVersion key = new DocumentVersion(new KnowledgeScope("private tenant", "kb"), "doc1", "v3");

    private SearchResult source(int i, String text) {
        var entry = new IndexEntry(text, Map.of("chunkId", "c" + (i + 1), "page", i + 7));
        return new SearchResult(new ChunkRef(key, i), entry, 1);
    }

    private List<SearchResult> rerank(String response, List<SearchResult> input) throws IOException {
        var calls = new CopyOnWriteArrayList<JsonNode>();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/rerank", exchange -> {
            try (exchange) {
                calls.add(mapper.readTree(exchange.getRequestBody()));
                var bytes = response.getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(200, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        String url = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
        try (var service = new OpenAICompatibleReranker(url, null, "ranker")) {
            var output = Reranker.of(service).rerank("capital", input);
            var docs = input.stream().map(r -> r.entry().text()).toList();
            var expected = mapper.valueToTree(Map.of("model", "ranker", "query", "capital", "documents", docs));
            assertEquals(List.of(expected), calls);
            return output;
        } finally {
            server.stop(0);
        }
    }

    @Test
    void mapsServiceOrderAndScoresToExactChunks() throws Exception {
        var input = List.of(source(0, "Paris is the capital of France."),
                source(1, "Berlin is the capital of Germany."), source(2, "London is the capital of UK."));
        var ranked = rerank("""
                {"results":[{"index":2,"document":{"text":"forged"},"relevance_score":0.95},
                            {"index":0,"relevance_score":0.82}]}
                """, input);
        assertEquals(List.of("c3", "c1"), ranked.stream().map(r -> r.entry().metadata().get("chunkId")).toList());
        assertEquals(List.of(0.95, 0.82), ranked.stream().map(SearchResult::score).toList());
        for (int i = 0; i < 2; i++) {
            var original = input.get(i == 0 ? 2 : 0);
            assertEquals(original.ref(), ranked.get(i).ref());
            assertEquals(original.entry(), ranked.get(i).entry());
        }
    }

    @Test
    void skipsInvalidIndicesWithoutInventingSources() throws Exception {
        var first = source(0, "doc1");
        var ranked = rerank("""
                {"results":[{"index":-1,"relevance_score":1},{"index":0,"relevance_score":0.9},
                            {"index":5,"relevance_score":0.8},{"index":0,"relevance_score":0.6}]}
                """, List.of(first));
        assertEquals(List.of(new SearchResult(first.ref(), first.entry(), 0.9)), ranked);
        assertEquals("c1", ranked.getFirst().entry().metadata().get("chunkId"));
    }

    @Test
    void duplicateBodiesTravelInOrderAndMapBackToDistinctPages() throws IOException {
        var input = List.of(source(0, "same"), source(1, "different"), source(2, "same"));
        var output = rerank("""
                {"results":[{"index":2,"relevance_score":0.9},{"index":0,"relevance_score":0.8}]}
                """, input);
        assertEquals(List.of(2, 0), output.stream().map(hit -> hit.ref().chunkIndex()).toList());
        assertEquals(List.of(9, 7), output.stream().map(hit -> hit.entry().metadata().get("page")).toList());
        assertEquals(List.of("c3", "c1"), output.stream().map(hit -> hit.entry().metadata().get("chunkId")).toList());
    }
}
