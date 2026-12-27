package io.github.nondirectional.nonchain.elasticsearch;

import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.model.RerankModel;
import io.github.nondirectional.nonchain.rag.ChunkRef;
import io.github.nondirectional.nonchain.rag.ContextExpansionRequest;
import io.github.nondirectional.nonchain.rag.DocumentVersion;
import io.github.nondirectional.nonchain.rag.IndexEntry;
import io.github.nondirectional.nonchain.rag.KnowledgeIndex;
import io.github.nondirectional.nonchain.rag.KnowledgeScope;
import io.github.nondirectional.nonchain.rag.MetadataFilter;
import io.github.nondirectional.nonchain.rag.Reranker;
import io.github.nondirectional.nonchain.rag.RetrievalDiagnostics;
import io.github.nondirectional.nonchain.rag.RetrievalOptions;
import io.github.nondirectional.nonchain.rag.RetrievalWindows;
import io.github.nondirectional.nonchain.rag.SearchQuery;
import io.github.nondirectional.nonchain.rag.SearchResult;
import io.github.nondirectional.nonchain.rag.VersionConflictException;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;
import java.util.stream.Stream;

import static io.github.nondirectional.nonchain.rag.MetadataFilter.Operator.*;
import static io.github.nondirectional.nonchain.rag.MetadataFilter.condition;
import static org.junit.jupiter.api.Assertions.*;

/** Run only through test-elasticsearch.sh on a disposable loopback server. */
class ElasticsearchIT {
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "handbooks");
    private final String indexName = "nonchain-it-" + UUID.randomUUID();
    private final DocumentVersion key = new DocumentVersion(scope, "doc:😀", "v1");

    private ElasticsearchKnowledgeStore view(KnowledgeScope authorized) {
        var endpoint = URI.create(System.getProperty("nonchain.test.elasticsearch"));
        assertEquals("127.0.0.1", endpoint.getHost());
        return ElasticsearchKnowledgeStore.builder().endpoint(endpoint).index(indexName)
                .scope(authorized).dimensions(2).build();
    }

    @Test
    void roundTripsVersionsAndRetriesWithoutReembedding() {
        try (var store = view(scope)) {
            store.createIndex();
            assertThrows(ElasticsearchException.class, store::createIndex);
            assertTrue(store.find(key).isEmpty());
            var calls = new AtomicInteger();
            var index = KnowledgeIndex.builder().store(store).batchSize(1).embeddings((texts, token) -> {
                calls.incrementAndGet();
                return List.of(Embedding.of(0.12345679f, -1.25f));
            }).build();
            Map<String, Object> metadata = Map.of("line", 1, "page", 1L, "large", 9007199254740993L,
                    "field.dot", true, "x", -0.0, "max", Double.MAX_VALUE, "min", Double.MIN_VALUE, "blank", "");
            var input = List.of(new IndexEntry("第一条\n政策", metadata), new IndexEntry("visitor policy"));
            var refs = index.upsertEntries(key.documentId(), key.version(), input);
            assertEquals(refs, index.upsertEntries(key.documentId(), key.version(), input));
            var document = store.find(key).orElseThrow();
            assertEquals(2, calls.get());
            assertEquals(2, document.chunks().size());
            for (int i = 0; i < 2; i++) {
                var chunk = document.chunks().get(i);
                assertEquals(refs.get(i), chunk.ref());
                assertEquals(input.get(i), chunk.entry());
                assertArrayEquals(new float[] { 0.12345679f, -1.25f }, chunk.vector());
            }
            assertThrows(VersionConflictException.class, () -> index.upsert(key.documentId(), "v1", List.of("changed")));
            assertEquals(2, calls.get());
            index.upsert(key.documentId(), "v2", List.of("changed"));
            assertEquals(document, store.find(key).orElseThrow());
            assertEquals("changed", store.find(new DocumentVersion(scope, key.documentId(), "v2"))
                    .orElseThrow().chunks().getFirst().entry().text());
        }
    }

    @Test
    void allRacingWritersObserveOneCompleteWinner() throws Exception {
        try (var store = view(scope); var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            store.createIndex();
            int writers = 6;
            var barrier = new CyclicBarrier(writers);
            var jobs = IntStream.rangeClosed(1, writers).mapToObj(number -> pool.submit(() -> {
                var index = KnowledgeIndex.builder().store(store).embeddings((texts, token) -> {
                    try {
                        barrier.await(15, TimeUnit.SECONDS);
                    } catch (Exception failure) {
                        throw new AssertionError(failure);
                    }
                    return texts.stream().map(t -> Embedding.of(number, 1)).toList();
                }).build();
                return index.upsert(key.documentId(), "v1", List.of("page one", "page two"));
            })).toList();
            var first = jobs.getFirst().get(30, TimeUnit.SECONDS);
            for (var job : jobs) {
                assertEquals(first, job.get(30, TimeUnit.SECONDS));
            }
            var chunks = store.find(key).orElseThrow().chunks();
            assertEquals(2, chunks.size());
            assertArrayEquals(chunks.getFirst().vector(), chunks.getLast().vector());
            assertTrue(chunks.getFirst().vector()[0] >= 1 && chunks.getFirst().vector()[0] <= writers);
        }
    }

    private static KnowledgeIndex indexed(ElasticsearchKnowledgeStore store) {
        return KnowledgeIndex.builder().store(store).embeddings((texts, token) -> texts.stream().map(value -> {
            if (value.startsWith("opposite")) return Embedding.of(-1, 0);
            if (value.startsWith("middle")) return Embedding.of(1, 1);
            if (value.startsWith("far")) return Embedding.of(0, 1);
            return Embedding.of(1, 0);
        }).toList()).build();
    }

    @Test
    void limitsGloballyAcrossParentsAndReturnsTheCorrectNeighbors() {
        try (var store = view(scope)) {
            store.createIndex();
            var index = indexed(store);
            var paragraphs = List.of("far 访客登记", "middle 访客接待", "访客入口", "opposite 访客");
            var originals = index.upsert("guide", "1", paragraphs);
            assertEquals(originals, index.upsert("guide", "1", paragraphs));
            var other = index.upsert("guide", "2", List.of("middle 访客登记", "far waiting"));
            var first = index.upsert("entry", "1", List.of("reception"));
            var query = SearchQuery.builder().text("访客").vector(1, 0).build();
            var windows = new RetrievalWindows(4, 3, 3, 2);
            var recall = store.recall(query, windows);
            assertEquals(4, recall.vectors().size());
            assertEquals(3, recall.keywords().size());
            var tie = Comparator.comparing(ChunkRef::id);
            var expected = Stream.concat(
                    Stream.of(originals.get(2), first.getFirst()).sorted(tie),
                    Stream.of(other.getFirst(), originals.get(1)).sorted(tie)).toList();
            assertEquals(expected, recall.vectors().stream().map(SearchResult::ref).toList());
            assertEquals(2, recall.vectors().getFirst().score(), 0.00001);
            assertEquals(1 + Math.sqrt(0.5), recall.vectors().getLast().score(), 0.00001);
            assertTrue(recall.keywords().stream().allMatch(hit -> hit.entry().text().contains("访客")));
            var all = store.recall(query, RetrievalWindows.defaults());
            assertEquals(5, all.keywords().size());
            assertEquals(7, all.vectors().size());
            assertEquals(originals.get(3), all.vectors().getLast().ref());
            assertEquals(0, all.vectors().getLast().score(), 0.00001);
            var response = index.retriever().retrieve("访客", RetrievalOptions.builder()
                    .windows(windows).diagnostics(true).build());
            assertEquals(2, response.results().size());
            var info = response.diagnostics().orElseThrow();
            assertEquals(4, info.vectorHits());
            assertEquals(3, info.keywordHits());
            assertEquals(3, info.candidateCount());
            assertEquals(RetrievalDiagnostics.FusionLocation.CLIENT, info.fusionLocation());
            var expansion = store.expand(new ContextExpansionRequest(originals.get(2), 2, 1));
            assertEquals(originals, expansion.chunks().stream().map(SearchResult::ref).toList());
        }
    }

    @Test
    void filtersBothLanesBeforeTruncationAndProtectsOtherTenantsAndLibraries() {
        try (var store = view(scope); var tenant = view(new KnowledgeScope("another", "handbooks"));
                var library = view(new KnowledgeScope("tenant", "other"))) {
            store.createIndex();
            var index = indexed(store);
            for (var foreign : List.of(tenant, library)) {
                var refs = indexed(foreign).upsert("guide", "1", List.of("private visitor visitor", "secret"));
                assertThrows(IllegalArgumentException.class, () -> store.find(refs.getFirst().document()));
                assertThrows(IllegalArgumentException.class, () -> store.expand(new ContextExpansionRequest(refs.getFirst())));
            }
            var refs = index.upsertEntries("guide", "1", List.of(
                    new IndexEntry("visitor visitor", Map.of("page", 1, "kb", "other")),
                    new IndexEntry("far visitor", Map.of("page", 2, "tenant", "another"))));
            index.upsertEntries("other", "1", List.of(new IndexEntry("visitor", Map.of("page", 2))));
            var calls = new AtomicInteger();
            var options = RetrievalOptions.builder().windows(new RetrievalWindows(1, 1, 1, 1))
                    .reranker(Reranker.of((q, texts, n) -> {
                        calls.incrementAndGet();
                        assertEquals(List.of("far visitor"), texts);
                        return List.of(new RerankModel.Score(0, 1.0));
                    })).diagnostics(true).build();
            var retriever = index.retriever();
            for (var excluded : List.of(SearchQuery.builder().text("private").build(),
                    SearchQuery.builder().text("visitor").vector(1, 0).knowledgeBaseIds(List.of("other")).build(),
                    SearchQuery.builder().text("visitor").vector(1, 0)
                            .metadataFilter(condition("page", GT, 2)).build())) {
                assertTrue(retriever.search(excluded, options).results().isEmpty());
            }
            assertEquals(0, calls.get());
            for (var filtered : List.of(SearchQuery.builder().text("visitor").vector(1, 0)
                    .documentIds(List.of("guide")).metadataFilter(condition("page", EQ, 2)).build(),
                    SearchQuery.builder().text("visitor").vector(1, 0)
                            .knowledgeBaseIds(List.of("other", "handbooks")).chunkIds(List.of(refs.get(1).id())).build())) {
                var response = retriever.search(filtered, options);
                assertEquals(refs.get(1), response.results().getFirst().ref());
                assertEquals(1, response.diagnostics().orElseThrow().vectorHits());
                assertEquals(1, response.diagnostics().orElseThrow().keywordHits());
            }
            assertEquals(2, calls.get());
        }
    }

    @Test
    void textAndVectorPredicatesMatchTheSameScalarTruthTable() {
        try (var store = view(scope)) {
            store.createIndex();
            var index = indexed(store);
            var input = List.of(new IndexEntry("policy", Map.of("x.y", 9007199254740993L, "a", true, "s", "😀")),
                    new IndexEntry("policy", Map.of("x.y", 9007199254740992.0, "a", false, "s", "\uE000")),
                    new IndexEntry("policy", Map.of("x.y", -0.25, "other", true, "s", "")),
                    new IndexEntry("policy", Map.of("x.y", "1", "other", 9007199254740993L)),
                    new IndexEntry("policy"));
            var refs = index.upsertEntries("guide", "1", input);
            var vector = SearchQuery.builder().vector(1, 0);
            var text = SearchQuery.builder().text("policy");
            for (var predicate : List.of(condition("x.y", GT, 9007199254740992L),
                    condition("x.y", GTE, 9007199254740992.0), condition("x.y", LT, 0),
                    condition("x.y", LTE, -0.25), condition("x.y", EQ, 9007199254740993L),
                    condition("x.y", IN, List.of(9007199254740993L, "1", false)),
                    condition("s", GT, "\uE000"), condition("s", EQ, ""), condition("a", NE, true),
                    condition("x.y", EXISTS, null), MetadataFilter.not(condition("x.y", EXISTS, null)),
                    MetadataFilter.and(List.of(condition("a", EQ, false), condition("x.y", GT, 0))),
                    MetadataFilter.or(List.of(condition("s", LTE, ""), condition("a", IN, List.of(false, 2)))))) {
                var expected = IntStream.range(0, input.size()).filter(i -> predicate.test(input.get(i).metadata()))
                        .mapToObj(refs::get).toList();
                for (var builder : List.of(text, vector)) {
                    var hits = store.recall(builder.metadataFilter(predicate).build(), RetrievalWindows.defaults());
                    var actual = builder == text ? hits.keywords() : hits.vectors();
                    assertEquals(expected, actual.stream().map(SearchResult::ref).toList());
                    assertTrue((builder == text ? hits.vectors() : hits.keywords()).isEmpty());
                }
            }
        }
    }

    @Test
    void cosineHandlesExtremeFiniteVectorsAndRoundTripsOriginals() {
        try (var store = view(scope)) {
            store.createIndex();
            var index = KnowledgeIndex.builder().store(store).embeddings((texts, token) -> texts.stream()
                    .map(t -> "tiny".equals(t) ? Embedding.of(Float.MIN_VALUE, 0)
                            : Embedding.of(-Float.MAX_VALUE, Float.MAX_VALUE)).toList()).build();
            var refs = index.upsert(key.documentId(), key.version(), List.of("tiny", "huge"));
            var contents = store.find(key).orElseThrow().chunks();
            assertArrayEquals(new float[] { Float.MIN_VALUE, 0 }, contents.getFirst().vector());
            assertArrayEquals(new float[] { -Float.MAX_VALUE, Float.MAX_VALUE }, contents.getLast().vector());
            for (int i = 0; i < 2; i++) {
                var query = SearchQuery.builder().vector(contents.get(i).vector()).build();
                var best = index.retriever().search(query).results().getFirst();
                assertEquals(refs.get(i), best.ref());
                assertEquals(2, best.score(), 0.00001);
            }
        }
    }
}
