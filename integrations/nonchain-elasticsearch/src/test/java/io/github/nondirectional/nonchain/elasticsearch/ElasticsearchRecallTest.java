package io.github.nondirectional.nonchain.elasticsearch;

import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.nondirectional.nonchain.rag.ChunkRef;
import io.github.nondirectional.nonchain.rag.DocumentVersion;
import io.github.nondirectional.nonchain.rag.KnowledgeIndex;
import io.github.nondirectional.nonchain.rag.KnowledgeScope;
import io.github.nondirectional.nonchain.rag.MetadataFilter;
import io.github.nondirectional.nonchain.rag.Reranker;
import io.github.nondirectional.nonchain.rag.RetrievalOptions;
import io.github.nondirectional.nonchain.rag.RetrievalWindows;
import io.github.nondirectional.nonchain.rag.SearchQuery;
import org.junit.jupiter.api.Test;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.elasticsearch.ElasticFixture.JSON;
import static io.github.nondirectional.nonchain.rag.MetadataFilter.Operator.EQ;
import static org.junit.jupiter.api.Assertions.*;

class ElasticsearchRecallTest {
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "manual");
    private final DocumentVersion key = new DocumentVersion(scope, "policies", "1");
    private final RetrievalWindows windows = new RetrievalWindows(7, 5, 4, 3);
    private final SearchQuery text = SearchQuery.builder().text("visitors").build();

    private ElasticsearchKnowledgeStore open(ElasticFixture fixture) {
        return ElasticsearchKnowledgeStore.builder().endpoint(fixture.uri()).scope(scope).index("books").dimensions(2).build();
    }

    private ObjectNode response() {
        var response = JSON.createObjectNode().put("timed_out", false);
        response.putObject("_shards").put("total", 1).put("successful", 1).put("failed", 0);
        var hits = response.putObject("hits");
        hits.putObject("total").put("value", 0).put("relation", "eq");
        hits.putArray("hits");
        return response;
    }

    private ObjectNode match(DocumentVersion version, int i, double score) {
        var root = JSON.createObjectNode().put("_index", "books").put("_id", version.id());
        root.putArray("sort").add(score).add(version.id());
        root.putObject("_source").put("tenant", version.scope().tenantId())
                .put("kb", version.scope().knowledgeBaseId()).put("documentId", version.documentId())
                .put("version", version.version()).put("versionId", version.id());
        var matches = root.putObject("inner_hits").putObject("parts").putObject("hits");
        matches.putObject("total").put("value", 1).put("relation", "eq");
        var hit = matches.putArray("hits").addObject().put("_index", "books").put("_id", version.id());
        hit.putObject("_nested").put("field", "chunks").put("offset", i);
        hit.putNull("_score");
        hit.putArray("sort").add(score).add(i);
        hit.putObject("_source").put("chunkIndex", i).put("chunkId", new ChunkRef(version, i).id())
                .put("text", "visitors at reception").putArray("fields").addObject().put("k", "dept.name").put("s", "HQ");
        return root;
    }

    private ObjectNode with(ObjectNode... documents) {
        var result = response();
        ((ObjectNode) result.at("/hits/total")).put("value", documents.length);
        var hits = ((ObjectNode) result.path("hits")).putArray("hits");
        for (var document : documents) {
            hits.add(document);
        }
        return result;
    }

    @Test
    void bothLanesEnforceRootAndNestedFiltersAndTheirOwnLimits() throws Exception {
        try (var fixture = new ElasticFixture(); var store = open(fixture)) {
            fixture.reply(200, with(match(key, 1, 1.2)).toString());
            fixture.reply(200, with(match(key, 1, 0.4)).toString());
            var ref = new ChunkRef(key, 1);
            var query = SearchQuery.builder().text("visitors").vector(1, 0).knowledgeBaseIds(List.of("other", "manual"))
                    .documentIds(List.of("policies")).chunkIds(List.of(ref.id()))
                    .metadataFilter(MetadataFilter.condition("dept.name", EQ, "HQ")).build();
            var result = store.recall(query, windows);
            assertEquals(1.2, result.vectors().getFirst().score());
            assertEquals(0.4, result.keywords().getFirst().score());
            assertEquals(ref, result.vectors().getFirst().ref());
            assertEquals("HQ", result.keywords().getFirst().entry().metadata().get("dept.name"));
            assertEquals(2, fixture.requests().size());
            for (int i = 0; i < 2; i++) {
                var request = fixture.requests().get(i);
                assertEquals("POST", request.method());
                assertEquals("/books/_search", request.path());
                var body = request.body();
                assertEquals(i == 0 ? 7 : 5, body.path("size").intValue());
                assertEquals("tenant", body.at("/query/bool/filter/0/term/tenant").textValue());
                assertEquals("manual", body.at("/query/bool/filter/1/term/kb").textValue());
                assertEquals("policies", body.at("/query/bool/filter/2/terms/documentId/0").textValue());
                assertFalse(body.toString().contains("other"));
                var nested = body.at("/query/bool/must/nested");
                assertEquals("chunks", nested.path("path").asText());
                assertEquals(body.path("size"), nested.at("/inner_hits/size"));
                assertEquals("max", nested.path("score_mode").asText());
                var predicate = i == 0 ? nested.at("/query/script_score/query/bool") : nested.at("/query/bool");
                assertEquals(ref.id(), predicate.at("/filter/0/terms/chunks.chunkId/0").asText());
                assertEquals("chunks.fields", predicate.at("/filter/1/nested/path").asText());
                assertFalse(predicate.toString().contains("fields.dept.name"));
                if (i == 0) {
                    assertEquals(2, nested.at("/query/script_score/script/params/v").size());
                } else {
                    assertEquals("visitors", predicate.at("/must/match/chunks.text").asText());
                }
            }
        }
    }

    @Test
    void excludedScopeOrWrongVectorDoesNotDispatch() throws Exception {
        try (var fixture = new ElasticFixture(); var store = open(fixture)) {
            var excluded = SearchQuery.builder().text("visitors").vector(1, 0).knowledgeBaseIds(List.of("off")).build();
            var results = store.recall(excluded, windows);
            assertTrue(results.keywords().isEmpty());
            assertTrue(results.vectors().isEmpty());
            assertThrows(IllegalArgumentException.class, () -> store.recall(SearchQuery.builder().vector(1).build(), windows));
            var filtered = SearchQuery.builder().vector(1).documentIds(List.of("missing")).build();
            assertThrows(IllegalArgumentException.class, () -> store.recall(filtered, windows));
            assertTrue(fixture.requests().isEmpty());
        }
    }

    @Test
    void zeroIsExplicitAndPartialOrTimedOutResultsAreErrors() throws Exception {
        try (var fixture = new ElasticFixture(); var store = open(fixture)) {
            fixture.reply(200, response().toString());
            assertTrue(store.recall(text, windows).keywords().isEmpty());
            var failedShard = response();
            ((ObjectNode) failedShard.path("_shards")).put("failed", 1);
            var partial = response();
            ((ObjectNode) partial.path("_shards")).put("total", 2);
            var missing = response();
            ((ObjectNode) missing.at("/hits/total")).put("value", 1);
            for (var bad : List.of(JSON.createObjectNode(), response().put("timed_out", true),
                    response().put("terminated_early", true), failedShard, partial, missing)) {
                fixture.reply(200, bad.toString());
                var failure = assertThrows(ElasticsearchException.class, () -> store.recall(text, windows));
                assertEquals(bad.path("timed_out").booleanValue() ? ElasticsearchException.Reason.TIMEOUT
                        : ElasticsearchException.Reason.INVALID_RESPONSE, failure.reason());
            }
        }
    }

    @Test
    void neverTrustsForeignSourcesInvalidOffsetsOrOutOfFilterResults() throws Exception {
        try (var fixture = new ElasticFixture(); var store = open(fixture)) {
            var wrong = new DocumentVersion(new KnowledgeScope("other", "manual"), "policies", "1");
            var mismatchedIndex = match(key, 1, 1);
            var path = "/inner_hits/parts/hits/hits/0";
            ((ObjectNode) mismatchedIndex.at(path + "/_nested")).put("offset", 2);
            var forged = match(key, 1, 1);
            ((ObjectNode) forged.at(path + "/_source")).put("chunkId", "made up");
            var scoreMissing = match(key, 1, 1);
            ((ObjectNode) scoreMissing.at(path)).remove("sort");
            var incomplete = match(key, 1, 1);
            ((ObjectNode) incomplete.at("/inner_hits/parts/hits/total")).put("value", 4);
            for (var bad : List.of(match(wrong, 0, 1), mismatchedIndex, forged, incomplete, scoreMissing)) {
                fixture.reply(200, with(bad).toString());
                assertThrows(ElasticsearchException.class, () -> store.recall(text, windows));
            }
            fixture.reply(200, with(match(key, 1, 1)).toString());
            var filtered = SearchQuery.builder().text("q").metadataFilter(MetadataFilter.condition("k", EQ, "x")).build();
            assertThrows(ElasticsearchException.class, () -> store.recall(filtered, windows));
        }
    }

    @Test
    void secondLaneFailureDoesNotReturnPartialHybridResults() throws Exception {
        try (var fixture = new ElasticFixture(); var store = open(fixture)) {
            fixture.reply(200, with(match(key, 0, 1)).toString());
            fixture.reply(500, "private-body");
            var query = SearchQuery.builder().text("private-query").vector(1, 2).build();
            var failure = assertThrows(ElasticsearchException.class, () -> store.recall(query, windows));
            assertEquals(ElasticsearchException.Reason.HTTP_STATUS, failure.reason());
            assertFalse(failure.toString().contains("private"));
        }
    }

    @Test
    void inconsistentSourcesAndOversizeWindowsStopTheWholeQuery() throws Exception {
        try (var fixture = new ElasticFixture(); var store = open(fixture)) {
            var hybrid = SearchQuery.builder().text("visitors").vector(1, 0).build();
            assertThrows(IllegalArgumentException.class,
                    () -> store.recall(hybrid, new RetrievalWindows(8, 1001, 3, 2)));
            assertTrue(fixture.requests().isEmpty());
            fixture.reply(200, with(match(key, 0, 1), match(key, 1, 2)).toString());
            assertThrows(ElasticsearchException.class, () -> store.recall(text, windows));
            var last = match(key, 0, 2);
            ((ObjectNode) last.at("/inner_hits/parts/hits/hits/0/_source")).put("text", "inconsistent");
            fixture.reply(200, with(match(key, 0, 1)).toString());
            fixture.reply(200, with(last).toString());
            assertThrows(ElasticsearchException.class, () -> store.recall(hybrid, windows));
        }
    }

    @Test
    void validatesAgreementAcrossLanesBeforeTakingGlobalChunkWindows() throws Exception {
        try (var fixture = new ElasticFixture(); var store = open(fixture)) {
            var query = SearchQuery.builder().text("visitors").vector(1, 0).build();
            var top = match(new DocumentVersion(scope, "top", "v1"), 0, 2);
            var second = match(key, 0, 1.8);
            var extra = match(key, 1, 1.1);
            var parts = (ObjectNode) second.at("/inner_hits/parts/hits");
            ((ObjectNode) parts.path("total")).put("value", 2);
            ((ArrayNode) parts.path("hits"))
                    .add(extra.at("/inner_hits/parts/hits/hits/0"));
            var conflicting = match(key, 1, 1.5);
            ((ObjectNode) conflicting.at("/inner_hits/parts/hits/hits/0/_source")).put("text", "different");
            fixture.reply(200, with(top, second).toString());
            fixture.reply(200, with(conflicting).toString());
            var limits = new RetrievalWindows(2, 2, 2, 1);
            assertThrows(ElasticsearchException.class, () -> store.recall(query, limits));
        }
    }

    @Test
    void timeoutCoversTheBodyAndDoesNotPublishPartialSuccess() throws Exception {
        try (var fixture = new ElasticFixture(); var store = ElasticsearchKnowledgeStore.builder()
                .endpoint(fixture.uri()).index("books").scope(scope).dimensions(2)
                .timeout(Duration.ofMillis(1000)).build(); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var calls = new AtomicInteger();
            var options = RetrievalOptions.builder().trace(info -> calls.incrementAndGet())
                    .reranker(Reranker.of((question, texts, n) -> {
                        calls.incrementAndGet();
                        return List.of();
                    })).build();
            var retriever = KnowledgeIndex.builder().store(store).embeddings((texts, t) -> fail()).build().retriever();
            fixture.reply(200, response().toString());
            assertTrue(retriever.search(text).results().isEmpty());
            fixture.holdBody(with(match(key, 1, 1)).toString());
            try {
                var future = pool.submit(() -> assertThrows(ElasticsearchException.class,
                        () -> retriever.search(text, options)));
                assertTrue(fixture.startedBody());
                assertEquals(ElasticsearchException.Reason.TIMEOUT, future.get(5, TimeUnit.SECONDS).reason());
                assertEquals(0, calls.get());
                // Closing the client must also complete while the server is still withholding the body.
                pool.submit(store::close).get(3, TimeUnit.SECONDS);
            } finally {
                fixture.finishBody();
            }
        }
    }

    @Test
    void interruptionCancelsAStalledReadAndKeepsTheInterruptFlag() throws Exception {
        try (var fixture = new ElasticFixture(); var store = open(fixture);
                var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            fixture.holdBody(response().toString());
            var reader = new AtomicReference<Thread>();
            try {
                var task = pool.submit(() -> {
                    reader.set(Thread.currentThread());
                    assertThrows(CancellationException.class, () -> store.recall(text, windows));
                    return Thread.currentThread().isInterrupted();
                });
                assertTrue(fixture.startedBody());
                reader.get().interrupt();
                assertTrue(task.get(3, TimeUnit.SECONDS));
            } finally {
                fixture.finishBody();
            }
        }
    }
}
