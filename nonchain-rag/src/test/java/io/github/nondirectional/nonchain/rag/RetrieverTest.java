package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.model.EmbeddingModel;
import io.github.nondirectional.nonchain.model.RerankModel.Score;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Supplier;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class RetrieverTest {
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "policies");
    private final InMemoryKnowledgeStore.Database db = new InMemoryKnowledgeStore.Database();
    private final InMemoryKnowledgeStore store = db.open(scope);
    private final EmbeddingModel model = (texts, token) -> texts.stream().map(t -> Embedding.of(1, 0)).toList();
    private final KnowledgeIndex index = index(store);
    private final RetrievalWindows windows = new RetrievalWindows(7, 6, 5, 3);

    private KnowledgeIndex index(KnowledgeStore backend) {
        return KnowledgeIndex.builder().store(backend).embeddings(model).build();
    }

    private RetrievalOptions.Builder options() {
        return RetrievalOptions.builder().windows(windows).diagnostics(true);
    }

    private abstract class Backend implements RecallBackend {
        public KnowledgeScope scope() { return scope; }
        public Optional<IndexedDocument> find(DocumentVersion key) { return fail(); }
        public IndexedDocument putIfAbsent(IndexedDocument document) { return fail(); }
    }

    private SearchResult hit(int i, KnowledgeScope origin) {
        var key = new DocumentVersion(origin, "doc", "v1");
        return new SearchResult(new ChunkRef(key, i), new IndexEntry("secret entry " + i), 100 - i);
    }

    @Test
    void fourthCandidateMovesIntoTopThreeAfterReranking() {
        var paragraphs = IntStream.range(0, 9).mapToObj(i -> "policy " + i).toList();
        var refs = index.upsert("book", "1", paragraphs);
        var retriever = index.retriever();
        var initial = retriever.retrieve("policy", RetrievalOptions.builder()
                .windows(new RetrievalWindows(7, 6, 5, 5)).build());
        assertEquals(refs.subList(0, 5), initial.results().stream().map(SearchResult::ref).toList());
        var reranker = Reranker.of((query, texts, n) -> {
            assertEquals(paragraphs.subList(0, 5), texts);
            assertEquals(5, n);
            return List.of(new Score(3, 1), new Score(0, 0.9), new Score(2, 0.7),
                    new Score(1, 0.5), new Score(4, 0.1));
        });
        var ranked = retriever.retrieve("policy", options().reranker(reranker).build());
        assertEquals(List.of(refs.get(3), refs.get(0), refs.get(2)),
                ranked.results().stream().map(SearchResult::ref).toList());
        var data = ranked.diagnostics().orElseThrow();
        assertEquals(7, data.vectorHits());
        assertEquals(6, data.keywordHits());
        assertEquals(5, data.candidateCount());
        assertEquals(3, data.returnedCount());
        assertEquals(RetrievalDiagnostics.FusionLocation.CLIENT, data.fusionLocation());
    }

    @Test
    void submitsFiftyBeforeTakingFive() {
        var texts = IntStream.range(0, 80).mapToObj(i -> "p" + i).toList();
        var refs = index.upsert("book", "v", texts);
        var options = options().windows(new RetrievalWindows(70, 60, 50, 5))
                .reranker(Reranker.of((query, documents, n) -> {
                    assertEquals(50, n);
                    assertEquals(texts.subList(0, 50), documents);
                    return IntStream.range(0, 50).mapToObj(i -> new Score(49 - i, 50 - i)).toList();
                })).build();
        var response = index.retriever().retrieve("search", options);
        assertEquals(refs.subList(45, 50).reversed(), response.results().stream().map(SearchResult::ref).toList());
        assertEquals(50, response.diagnostics().orElseThrow().candidateCount());
    }

    @Test
    void holdsBothBackendLanesToTheirOwnLimitsBeforeFusion() {
        var vector = IntStream.range(0, 10).mapToObj(i -> hit(i, scope)).toList();
        var keyword = List.of(hit(20, scope), hit(21, scope), hit(22, scope), hit(23, scope),
                hit(24, scope), hit(25, scope), hit(0, scope));
        var backend = new Backend() {
            public Recall recall(SearchQuery query, RetrievalWindows limits) {
                assertEquals("secret query", query.text());
                assertEquals(windows, limits);
                query.vector()[0] = -1;
                assertArrayEquals(new float[] { 1, 0 }, query.vector());
                assertFalse(query.toString().contains("secret"));
                return new Recall(vector, keyword);
            }
        };
        var response = index(backend).retriever().retrieve(" secret query ", options().build());
        assertEquals(List.of(hit(20, scope).ref(), hit(0, scope).ref(), hit(21, scope).ref()),
                response.results().stream().map(SearchResult::ref).toList());
        assertEquals(7, response.diagnostics().orElseThrow().vectorHits());
        assertEquals(6, response.diagnostics().orElseThrow().keywordHits());
    }

    @Test
    void onlyOtherScopesMatchSoEmptyDoesNotCallScorer() {
        for (var other : List.of(new KnowledgeScope("tenant2", "policies"), new KnowledgeScope("tenant", "kb"))) {
            index(db.open(other)).upsert("doc", "v1", List.of("secret"));
        }
        var options = options().reranker(Reranker.of((q, candidates, n) -> fail("empty"))).build();
        var response = index.retriever().retrieve("secret", options);
        assertTrue(response.results().isEmpty());
        assertTrue(response.diagnostics().orElseThrow().matchedRetrievers().isEmpty());
    }

    @Test
    void rejectsForeignOutputAndInconsistentEntriesBeforeSendingAnyText() {
        var other = new KnowledgeScope("private", "policies");
        var local = hit(0, scope);
        var foreign = hit(0, other);
        var mismatch = new SearchResult(local.ref(), new IndexEntry("different"), 1);
        assertRejected(() -> new Recall(List.of(local), List.of(foreign)));
        assertRejected(() -> new Recall(List.of(foreign), List.of()));
        assertRejected(() -> new Recall(List.of(local), List.of(mismatch)));
        assertRejected(() -> new Recall(List.of(local, local), List.of()));
    }

    private void assertRejected(Supplier<Recall> response) {
        var backend = new Backend() {
            public Recall recall(SearchQuery query, RetrievalWindows limits) { return response.get(); }
        };
        var scores = new AtomicInteger();
        var events = new AtomicInteger();
        var config = options().windows(new RetrievalWindows(1, 1, 1, 1))
                .reranker(Reranker.of((q, t, n) -> {
                    scores.incrementAndGet();
                    return List.of(new Score(0, 1));
                })).trace(data -> events.incrementAndGet()).build();
        var retriever = index(backend).retriever();
        var failure = assertThrows(IllegalArgumentException.class, () -> retriever.retrieve("q", config));
        assertFalse(failure.getMessage().contains("secret"));
        assertEquals(0, scores.get());
        assertEquals(0, events.get());
    }

    @Test
    void actualTraceAndDiagnosticsCarryNoRawSourcesOrSearchTerms() {
        index.upsertEntries("secret document", "secret version",
                List.of(new IndexEntry("secret paragraph", Map.of("secret field", "secret value"))));
        var trace = new ArrayList<RetrievalDiagnostics>();
        var config = options().trace(trace::add).build();
        var response = index.retriever().retrieve("secret", config);
        assertEquals(1, response.results().size());
        assertEquals("secret paragraph", response.results().getFirst().entry().text());
        var event = trace.getFirst();
        assertEquals(List.of("scope"), event.filtersApplied());
        assertEquals(List.of("vector", "keyword"), event.matchedRetrievers());
        assertEquals(event, response.diagnostics().orElseThrow());
        assertFalse(event.toString().contains("secret"));
        assertFalse(response.toString().contains("secret"));
    }

    @Test
    void exactCosineAndKeywordRanksAreIndependentAndStable() {
        var vectors = Map.of("访客 policy", Embedding.of(-Float.MAX_VALUE, 0),
                "other", Embedding.of(Float.MIN_VALUE, 0), "third", Embedding.of(0, 1));
        var managed = KnowledgeIndex.builder().store(store)
                .embeddings((texts, token) -> texts.stream().map(vectors::get).toList()).build();
        managed.upsert("book", "1", List.of("访客 policy", "other", "third"));
        var query = new SearchQuery("访客 POLICY", Embedding.of(Float.MAX_VALUE, 0));
        var recall = store.recall(query, windows);
        assertEquals(List.of("other", "third", "访客 policy"),
                recall.vectors().stream().map(r -> r.entry().text()).toList());
        assertEquals(List.of("访客 policy"), recall.keywords().stream().map(r -> r.entry().text()).toList());
        assertTrue(recall.vectors().stream().allMatch(r -> Double.isFinite(r.score())));
        assertThrows(UnsupportedOperationException.class, () -> recall.vectors().clear());
        assertThrows(IllegalArgumentException.class, () -> store.recall(new SearchQuery("q", Embedding.of(1)), windows));
    }

    @Test
    void queryAndProviderErrorsPropagateWithoutFallbackToEmpty() {
        var failure = new RuntimeException("model unavailable");
        var retriever = KnowledgeIndex.builder().store(store).embeddings((texts, token) -> {
            throw failure;
        }).build().retriever();
        assertThrows(IllegalArgumentException.class, () -> retriever.retrieve("   "));
        assertSame(failure, assertThrows(RuntimeException.class, () -> retriever.retrieve("hello")));
        var backend = new Backend() {
            public Recall recall(SearchQuery query, RetrievalWindows limits) { throw failure; }
        };
        assertSame(failure, assertThrows(RuntimeException.class, () -> index(backend).retriever().retrieve("q")));
        var zero = KnowledgeIndex.builder().store(store)
                .embeddings((texts, token) -> List.of(Embedding.of(0))).build().retriever();
        assertThrows(IllegalArgumentException.class, () -> zero.retrieve("q"));
    }

    @Test
    void simultaneousReadersSeeTheirOwnTenant() throws Exception {
        var other = index(db.open(new KnowledgeScope("other", "policies")));
        index.upsert("book", "1", List.of("ours"));
        other.upsert("book", "1", List.of("theirs"));
        var main = index.retriever();
        var secondary = other.retriever();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = IntStream.range(0, 32).mapToObj(i -> pool.submit(() ->
                    (i % 2 == 0 ? main : secondary).retrieve("q").results().getFirst().entry().text())).toList();
            for (int i = 0; i < tasks.size(); i++) {
                assertEquals(i % 2 == 0 ? "ours" : "theirs", tasks.get(i).get(5, TimeUnit.SECONDS));
            }
        }
    }

    @Test
    void keywordRankingUsesTermFrequencyAndDocumentLength() {
        var refs = index.upsert("book", "1", List.of("policy POLICY", "policy", "policy plus other text", "other"));
        var query = new SearchQuery("POLICY", Embedding.of(1, 0));
        var hits = store.recall(query, windows).keywords();
        assertEquals(refs.subList(0, 3), hits.stream().map(SearchResult::ref).toList());
        assertTrue(hits.getFirst().score() > hits.get(1).score());
        assertTrue(hits.get(1).score() > hits.getLast().score());
    }

    @Test
    void writeOnlyStoresAndChangedScopesCannotStartRecall() {
        var onlyWrites = new KnowledgeStore() {
            public KnowledgeScope scope() { return scope; }
            public Optional<IndexedDocument> find(DocumentVersion key) { return fail(); }
            public IndexedDocument putIfAbsent(IndexedDocument document) { return fail(); }
        };
        assertThrows(UnsupportedOperationException.class, () -> index(onlyWrites).retriever());
        var backend = new Backend() {
            KnowledgeScope active = scope;
            public KnowledgeScope scope() { return active; }
            public Recall recall(SearchQuery query, RetrievalWindows limits) { return fail(); }
        };
        var retriever = KnowledgeIndex.builder().store(backend)
                .embeddings((texts, token) -> fail("scope changed before embedding")).build().retriever();
        backend.active = new KnowledgeScope("other", "policies");
        assertThrows(IllegalStateException.class, () -> retriever.retrieve("q"));
    }

    @Test
    void changedScopeDuringRecallStopsRerankingEvenIfHitsClaimTheExpectedScope() {
        var backend = new Backend() {
            KnowledgeScope active = scope;
            public KnowledgeScope scope() { return active; }
            public Recall recall(SearchQuery query, RetrievalWindows limits) {
                active = new KnowledgeScope("other", "base");
                return new Recall(List.of(hit(0, scope)), List.of());
            }
        };
        var config = options().reranker(Reranker.of((q, t, n) -> fail("scope changed before reranking"))).build();
        assertThrows(IllegalStateException.class, () -> index(backend).retriever().retrieve("q", config));
    }

    @Test
    void rejectsConflictsAndDuplicatesEvenOutsideRequestedWindows() {
        var x = hit(0, scope);
        var y = new SearchResult(x.ref(), new IndexEntry("different"), 1);
        var forged = new SearchResult(x.ref(), new IndexEntry(x.entry().text(), Map.of("page", 2)), 2);
        var z = hit(1, scope);
        assertRejected(() -> new Recall(List.of(x, y), List.of()));
        assertRejected(() -> new Recall(List.of(z, y), List.of(x)));
        assertRejected(() -> new Recall(List.of(x), List.of(z, forged)));
        assertRejected(() -> new Recall(List.of(), List.of(z, z)));
        assertRejected(() -> new Recall(List.of(x, hit(4, new KnowledgeScope("other", "base"))), List.of()));
    }

    @Test
    void telemetryCannotSuppressCompletedRetrievalOnNonfatalFailures() {
        index.upsert("book", "v", List.of("answer"));
        var retriever = index.retriever();
        for (Throwable error : List.of(new AssertionError("observer"), new java.io.IOException("checked"),
                new IllegalStateException("runtime"))) {
            var calls = new AtomicInteger();
            var config = options().trace(event -> {
                calls.incrementAndGet();
                RetrieverTest.<RuntimeException>raise(error);
            }).build();
            var result = retriever.retrieve("answer", config);
            assertEquals(1, calls.get());
            assertEquals("answer", result.results().getFirst().entry().text());
            assertEquals(1, result.diagnostics().orElseThrow().returnedCount());
        }
    }

    @Test
    @SuppressWarnings("removal")
    void fatalObserverFailuresStillPropagate() {
        var retriever = index.retriever();
        for (Error fatal : List.of(new InternalError(), new ThreadDeath())) {
            var calls = new AtomicInteger();
            var config = options().trace(event -> {
                calls.incrementAndGet();
                throw fatal;
            }).build();
            assertSame(fatal, assertThrows(Error.class, () -> retriever.retrieve("question", config)));
            assertEquals(1, calls.get());
        }
    }

    @SuppressWarnings("unchecked")
    private static <E extends Throwable> void raise(Throwable error) throws E {
        throw (E) error;
    }
}
