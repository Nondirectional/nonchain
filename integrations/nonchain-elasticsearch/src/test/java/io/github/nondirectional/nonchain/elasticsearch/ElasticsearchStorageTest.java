package io.github.nondirectional.nonchain.elasticsearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.nondirectional.nonchain.rag.ChunkRef;
import io.github.nondirectional.nonchain.rag.DocumentVersion;
import io.github.nondirectional.nonchain.rag.IndexEntry;
import io.github.nondirectional.nonchain.rag.IndexedChunk;
import io.github.nondirectional.nonchain.rag.IndexedDocument;
import io.github.nondirectional.nonchain.rag.KnowledgeScope;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Map;

import static io.github.nondirectional.nonchain.elasticsearch.ElasticFixture.JSON;
import static org.junit.jupiter.api.Assertions.*;

class ElasticsearchStorageTest {
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "base");
    private final DocumentVersion key = new DocumentVersion(scope, "doc", "v1");

    private ElasticsearchKnowledgeStore.Builder configure(URI endpoint) {
        return ElasticsearchKnowledgeStore.builder().endpoint(endpoint).scope(scope).index("policies").dimensions(2);
    }

    private IndexedDocument document(DocumentVersion version) {
        var fields = Map.<String, Object>of("line", 1, "page", 1L, "level", 2.75, "name.with.dots", "v1",
                "large", 9007199254740993L, "flag", false, "negative", -0.0);
        var first = IndexedChunk.fromVector(new ChunkRef(version, 0), new IndexEntry("private", fields),
                new float[] { 0.5f, -1 });
        var next = IndexedChunk.fromVector(new ChunkRef(version, 1), new IndexEntry("other"),
                new float[] { 1, 0 });
        return new IndexedDocument(version, List.of(first, next));
    }

    private String stored(JsonNode body) {
        return JSON.createObjectNode().put("_index", "policies").put("_id", key.id()).put("found", true)
                .set("_source", body).toString();
    }

    private String created() {
        return """
                {"_index":"policies","_id":"%s","result":"created","_shards":{"failed":0,"successful":1}}
                """.formatted(key.id());
    }

    @Test
    void mappingAndWholeDocumentRoundTripUseOnlyTheBoundIndex() throws Exception {
        try (var server = new ElasticFixture();
             var store = configure(server.uri()).authorization("Bearer fixture").build()) {
            server.reply(200, """
                    {"acknowledged":true,"index":"policies","shards_acknowledged":true}
                    """);
            store.createIndex();
            var mapping = server.requests().getFirst();
            assertEquals("PUT", mapping.method());
            assertEquals("/policies", mapping.path());
            assertEquals("Bearer fixture", mapping.authorization());
            assertEquals("strict", mapping.body().at("/mappings/dynamic").asText());
            var chunks = mapping.body().at("/mappings/properties/chunks");
            assertEquals("nested", chunks.path("type").asText());
            assertEquals("nested", chunks.at("/properties/fields/type").asText());
            assertEquals(2, chunks.at("/properties/vector/dims").asInt());
            assertFalse(mapping.body().at("/settings/index.mapping.exclude_source_vectors").asBoolean(true));
            server.reply(201, created());
            var original = document(key);
            assertEquals(original, store.putIfAbsent(original));
            var write = server.requests().get(1);
            assertEquals("PUT", write.method());
            assertEquals("/policies/_create/" + key.id() + "?refresh=true", write.path());
            assertEquals(2, write.body().path("chunks").size());
            assertEquals("tenant", write.body().path("tenant").asText());
            assertEquals("base", write.body().path("kb").asText());
            assertFalse(write.body().toString().contains("fixture"));
            server.reply(200, stored(write.body()));
            assertEquals(original, store.find(key).orElseThrow());
            assertEquals("/policies/_doc/" + key.id(), server.requests().getLast().path());
            assertEquals("GET", server.requests().getLast().method());
        }
    }

    @Test
    void createConflictLoadsTheCommittedWinner() throws Exception {
        try (var server = new ElasticFixture(); var store = configure(server.uri()).build()) {
            server.reply(201, created());
            var winner = store.putIfAbsent(document(key));
            var prior = server.requests().getFirst().body();
            server.reply(409, """
                    {"error":{"type":"version_conflict_engine_exception"}}
                    """);
            server.reply(200, stored(prior));
            var rival = new IndexedDocument(key, List.of(winner.chunks().getFirst()));
            assertEquals(winner, store.putIfAbsent(rival));
            assertEquals(List.of("PUT", "PUT", "GET"), server.requests().stream().map(ElasticFixture.Request::method).toList());
        }
    }

    @Test
    void onlyAnExplicitMissingDocumentMeansNotFound() throws Exception {
        try (var server = new ElasticFixture(); var store = configure(server.uri()).build()) {
            server.reply(404, """
                    {"_index":"policies","_id":"%s","found":false}
                    """.formatted(key.id()));
            assertTrue(store.find(key).isEmpty());
            for (String malformed : List.of("{}", "{\"error\":{\"type\":\"index_not_found_exception\"}}",
                    "{\"found\":false,\"_id\":\"other\"}")) {
                server.reply(404, malformed);
                assertThrows(ElasticsearchException.class, () -> store.find(key));
            }
        }
    }

    @Test
    void rejectsForeignOrMalformedDocumentsAndWrongAcknowledgements() throws Exception {
        try (var server = new ElasticFixture(); var store = configure(server.uri()).build()) {
            server.reply(201, created());
            store.putIfAbsent(document(key));
            ObjectNode source = (ObjectNode) server.requests().getFirst().body();
            var badIndex = source.deepCopy();
            ((ObjectNode) badIndex.path("chunks").get(0)).put("chunkIndex", 1);
            var badVector = source.deepCopy();
            ((ObjectNode) badVector.path("chunks").get(0)).putArray("vector").add(0).add(0);
            for (var bad : List.of(source.deepCopy().put("tenant", "else"), source.deepCopy().put("kb", "else"),
                    source.deepCopy().put("version", "v2"), source.deepCopy().put("documentId", "wrong"),
                    badIndex, badVector, JSON.createObjectNode())) {
                server.reply(200, stored(bad));
                assertThrows(ElasticsearchException.class, () -> store.find(key));
            }
            for (String bad : List.of("{}", created().replace("created", "updated"),
                    created().replace(key.id(), "wrong"), created().replace("failed\":0", "failed\":1"))) {
                server.reply(201, bad);
                assertThrows(ElasticsearchException.class, () -> store.putIfAbsent(document(key)));
            }
            server.reply(200, "{\"acknowledged\":false}");
            assertThrows(ElasticsearchException.class, store::createIndex);
        }
    }

    @Test
    void scopeAndDimensionErrorsDoNotDispatch() throws Exception {
        try (var server = new ElasticFixture(); var store = configure(server.uri()).build()) {
            var wrong = new DocumentVersion(new KnowledgeScope("other", "base"), "doc", "v1");
            assertThrows(IllegalArgumentException.class, () -> store.find(wrong));
            assertThrows(IllegalArgumentException.class, () -> store.putIfAbsent(document(wrong)));
            var chunk = IndexedChunk.fromVector(new ChunkRef(key, 0), new IndexEntry("secret"), new float[] { 1 });
            assertThrows(IllegalArgumentException.class, () -> store.putIfAbsent(new IndexedDocument(key, List.of(chunk))));
            assertTrue(server.requests().isEmpty());
        }
    }

    @Test
    void validatesEndpointCredentialsIndexAndTimeout() {
        for (String uri : List.of("http://user:private@localhost", "ftp://host", "http://host/?private=x",
                "https://host/#private", "/relative", "http://host/path")) {
            var failure = assertThrows(IllegalArgumentException.class, () -> configure(URI.create(uri)).build());
            assertFalse(failure.toString().contains("private"));
        }
        var local = URI.create("http://127.0.0.1:9200");
        for (String name : List.of(" ", "UPPER", ".", "..", "../other", "a,b", "*", "v?bad", "x#f", "_all")) {
            assertThrows(IllegalArgumentException.class, () -> configure(local).index(name).build());
        }
        assertThrows(IllegalArgumentException.class, () -> configure(local).dimensions(0).build());
        assertThrows(IllegalArgumentException.class, () -> configure(local).timeout(Duration.ZERO).build());
        assertThrows(IllegalArgumentException.class, () -> configure(local).authorization("private\r\nHeader").build());
        assertThrows(IllegalArgumentException.class,
                () -> configure(URI.create("http://example.org")).authorization("private").build());
    }

    @Test
    void transportNeverFollowsRedirectsOrEchoesFailurePayloads() throws Exception {
        try (var server = new ElasticFixture();
             var store = configure(server.uri()).authorization("Bearer private-key").build()) {
            for (int code : List.of(307, 401, 408, 429, 500, 504, 200)) {
                server.reply(code, "private-body");
                var failure = assertThrows(ElasticsearchException.class, () -> store.find(key));
                var expected = switch (code) {
                    case 408, 504 -> ElasticsearchException.Reason.TIMEOUT;
                    case 200 -> ElasticsearchException.Reason.INVALID_RESPONSE;
                    default -> ElasticsearchException.Reason.HTTP_STATUS;
                };
                assertEquals(expected, failure.reason());
                assertFalse(failure.toString().contains("private"));
                assertNull(failure.getCause());
            }
            assertEquals(7, server.requests().size());
        }
    }

    @Test
    void timeoutIsAnError() throws Exception {
        try (var server = new ElasticFixture(); var store = configure(server.uri()).timeout(Duration.ofMillis(100)).build()) {
            server.delay(400);
            assertEquals(ElasticsearchException.Reason.TIMEOUT,
                    assertThrows(ElasticsearchException.class, () -> store.find(key)).reason());
        }
    }

    @Test
    void cannotPublishAStringTheDecoderWouldReject() {
        String limit = "a".repeat(20_000_000);
        var ref = new ChunkRef(key, 0);
        var acceptable = IndexedChunk.fromVector(ref, new IndexEntry(limit), new float[] { 1, 0 });
        assertEquals(limit, EsDocuments.encode(new IndexedDocument(key, List.of(acceptable)))
                .at("/chunks/0/text").textValue());
        var oversized = IndexedChunk.fromVector(ref, new IndexEntry(limit + "a"), new float[] { 1, 0 });
        assertThrows(IllegalArgumentException.class, () -> EsDocuments.encode(new IndexedDocument(key, List.of(oversized))));
    }

    @Test
    void disconnectBeforeResponseIsATransportError() throws Exception {
        try (var server = new ElasticFixture(); var store = configure(server.uri()).build()) {
            server.disconnect();
            server.disconnect(); // An idempotent GET may be retried by the HTTP client.
            var failure = assertThrows(ElasticsearchException.class, () -> store.find(key));
            assertEquals(ElasticsearchException.Reason.TRANSPORT, failure.reason());
            assertNull(failure.getCause());
        }
    }
}
