package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.rag.MetadataFilter.Operator.EQ;
import static org.junit.jupiter.api.Assertions.*;

class QueryIsolationTest {
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "manual");
    private final InMemoryKnowledgeStore.Database db = new InMemoryKnowledgeStore.Database();
    private final InMemoryKnowledgeStore store = db.open(scope);
    private final KnowledgeIndex index = index(store);

    private static KnowledgeIndex index(KnowledgeStore store) {
        return KnowledgeIndex.builder().store(store).embeddings((texts, c) -> texts.stream()
                .map(text -> text.contains("near") ? Embedding.of(1, 0) : Embedding.of(0, 1)).toList()).build();
    }

    @Test
    void copiesVectorInBothDirections() {
        float[] vector = { 0.1f, 0.2f };
        var builder = SearchQuery.builder().vector(vector);
        vector[0] = 5;
        var query = builder.build();
        assertArrayEquals(new float[] { 0.1f, 0.2f }, query.vector());
        query.vector()[1] = 3;
        assertArrayEquals(new float[] { 0.1f, 0.2f }, query.vector());
    }

    @Test
    void immutableLists() {
        var input = new ArrayList<>(List.of("id"));
        var builder = SearchQuery.builder().text("test").knowledgeBaseIds(input).documentIds(input).chunkIds(input);
        input.clear();
        var query = builder.build();
        for (var ids : List.of(query.knowledgeBaseIds(), query.documentIds(), query.chunkIds())) {
            assertEquals(List.of("id"), ids);
            assertThrows(UnsupportedOperationException.class, () -> ids.add("extra"));
        }
    }

    @Test
    void rejectsMissingOrBlankIds() {
        for (String bad : Arrays.asList(null, " ", "\uD800")) {
            var ids = Arrays.asList("one", bad);
            assertThrows(IllegalArgumentException.class, () -> SearchQuery.builder().text("x").knowledgeBaseIds(ids).build());
            assertThrows(IllegalArgumentException.class, () -> SearchQuery.builder().text("x").documentIds(ids).build());
            assertThrows(IllegalArgumentException.class, () -> SearchQuery.builder().text("x").chunkIds(ids).build());
        }
    }

    @Test
    void replacesIdsAtTheBuilderBoundary() {
        var old = List.of("one");
        var next = List.of("two", "three");
        var builder = SearchQuery.builder().text("q").knowledgeBaseIds(old).documentIds(old).chunkIds(old);
        var original = builder.build();
        var updated = builder.knowledgeBaseIds(next).documentIds(next).chunkIds(next).build();
        assertEquals(old, original.knowledgeBaseIds());
        assertEquals(old, original.documentIds());
        assertEquals(old, original.chunkIds());
        assertEquals(next, updated.knowledgeBaseIds());
        assertEquals(next, updated.documentIds());
        assertEquals(next, updated.chunkIds());
    }

    @Test
    void clearsAdditionalLimitsOnly() {
        index.upsert("same", "1", List.of("shared visible"));
        for (var other : List.of(new KnowledgeScope("tenant", "other"), new KnowledgeScope("else", "manual"))) {
            index(db.open(other)).upsert("same", "1", List.of("shared secret"));
        }
        var retriever = index.retriever();
        var builder = SearchQuery.builder().text("shared").knowledgeBaseIds(List.of("other"));
        assertTrue(retriever.search(builder.build()).results().isEmpty());
        var joined = builder.knowledgeBaseIds(List.of("manual", "other")).build();
        var cleared = builder.knowledgeBaseIds(null).build();
        assertTrue(cleared.knowledgeBaseIds().isEmpty());
        for (var query : List.of(joined, cleared)) {
            var results = retriever.search(query).results();
            assertEquals(1, results.size());
            assertEquals("shared visible", results.getFirst().entry().text());
        }
    }

    @Test
    void stableChunkIdsSeparateBoundariesVersionsAndTenants() {
        var key = new DocumentVersion(scope, "a:b", "c");
        var ref = new ChunkRef(key, 0);
        assertEquals(ref.id(), new ChunkRef(new DocumentVersion(scope, "a:b", "c"), 0).id());
        assertNotEquals(ref.id(), new ChunkRef(key, 1).id());
        for (var other : List.of(new DocumentVersion(scope, "a", "b:c"), new DocumentVersion(scope, "a:b", "d"),
                new DocumentVersion(new KnowledgeScope("other", "manual"), "a:b", "c"),
                new DocumentVersion(new KnowledgeScope("tenant", "other"), "a:b", "c"))) {
            assertNotEquals(ref.id(), new ChunkRef(other, 0).id());
        }
        assertFalse(ref.id().contains("tenant"));
    }

    @Test
    void eachLaneFiltersBeforeTakingItsWindow() {
        var near = new IndexEntry("near policy policy", Map.of("visible", false));
        var far = new IndexEntry("policy", Map.of("visible", true));
        index.upsertEntries("blocked", "1", List.of(near));
        var refs = index.upsertEntries("allowed", "1", List.of(near, far));
        index.upsertEntries("allowed", "2", List.of(near, far));
        var config = RetrievalOptions.builder().diagnostics(true).windows(new RetrievalWindows(1, 1, 1, 1)).build();
        for (var query : List.of(SearchQuery.builder().vector(1, 0), SearchQuery.builder().text("policy"),
                SearchQuery.builder().text("policy").vector(1, 0))) {
            var filtered = query.documentIds(List.of("allowed")).knowledgeBaseIds(List.of("manual"))
                    .chunkIds(List.of(refs.getLast().id())).metadataFilter(MetadataFilter.condition("visible", EQ, true))
                    .build();
            var response = index.retriever().search(filtered, config);
            assertEquals(List.of(refs.getLast()), response.results().stream().map(SearchResult::ref).toList());
            var metrics = response.diagnostics().orElseThrow();
            assertEquals(List.of("scope", "knowledgeBaseIds", "documentIds", "chunkIds", "metadata"),
                    metrics.filtersApplied());
            assertEquals(filtered.hasText() ? 1 : 0, metrics.keywordHits());
            assertEquals(filtered.hasVector() ? 1 : 0, metrics.vectorHits());
            assertEquals(filtered.mode() == RetrievalMode.HYBRID ? RetrievalDiagnostics.FusionLocation.CLIENT
                    : RetrievalDiagnostics.FusionLocation.NONE, metrics.fusionLocation());
            assertTrue(index.retriever().search(query.metadataFilter(MetadataFilter.condition("visible", EQ, false))
                    .build(), config).results().isEmpty());
        }
    }

    @Test
    void textOnlyUsesNoEmbeddingAndVectorOnlyCannotSendAnAbsentQuestionToReranker() {
        index.upsert("doc", "1", List.of("near policy", "other"));
        var retriever = KnowledgeIndex.builder().store(store).embeddings((texts, c) -> fail("already selected"))
                .build().retriever();
        assertEquals(1, retriever.search(SearchQuery.builder().text("policy").build()).results().size());
        var vector = SearchQuery.builder().vector(1, 0).build();
        assertEquals(2, retriever.search(vector).results().size());
        var options = RetrievalOptions.builder().reranker(Reranker.of((q, docs, n) -> fail("no question"))).build();
        assertThrows(IllegalArgumentException.class, () -> retriever.search(vector, options));
    }

    @Test
    void rejectsAnOutOfFilterResponseFromAnAdapterBeforeScoring() {
        var key = new DocumentVersion(scope, "doc", "1");
        var hit = new SearchResult(new ChunkRef(key, 0), new IndexEntry("secret"), 2);
        var calls = new AtomicInteger();
        var backend = new RecallBackend() {
            public KnowledgeScope scope() { return scope; }
            public Optional<IndexedDocument> find(DocumentVersion k) { return fail(); }
            public IndexedDocument putIfAbsent(IndexedDocument doc) { return fail(); }
            public Recall recall(SearchQuery query, RetrievalWindows windows) {
                calls.incrementAndGet();
                return new Recall(List.of(), List.of(hit));
            }
        };
        var retriever = index(backend).retriever();
        var options = RetrievalOptions.builder().reranker(Reranker.of((q, t, n) -> fail("bad source"))).build();
        assertTrue(retriever.search(SearchQuery.builder().text("q").knowledgeBaseIds(List.of("other")).build(),
                options).results().isEmpty());
        assertEquals(0, calls.get());
        for (var builder : List.of(SearchQuery.builder().text("q").documentIds(List.of("blocked")),
                SearchQuery.builder().text("q").chunkIds(List.of("unknown")),
                SearchQuery.builder().text("q").metadataFilter(MetadataFilter.condition("allowed", EQ, true)),
                SearchQuery.builder().vector(1, 0))) {
            var query = builder.build();
            var config = query.hasText() ? options : RetrievalOptions.builder().build();
            assertThrows(IllegalStateException.class, () -> retriever.search(query, config));
        }
        assertEquals(4, calls.get());
    }

    @Test
    void wrongDimensionsAreNotHiddenByEmptyFiltersWithinTheAuthorizedScope() {
        index.upsert("guide", "1", List.of("near"));
        var invalid = SearchQuery.builder().vector(1).documentIds(List.of("missing"));
        var traces = new AtomicInteger();
        var options = RetrievalOptions.builder().trace(d -> traces.incrementAndGet()).build();
        assertThrows(IllegalArgumentException.class, () -> index.retriever().search(invalid.build(), options));
        assertEquals(0, traces.get());
        var excluded = invalid.knowledgeBaseIds(List.of("other")).build();
        assertTrue(store.recall(excluded, RetrievalWindows.defaults()).vectors().isEmpty());
    }
}
