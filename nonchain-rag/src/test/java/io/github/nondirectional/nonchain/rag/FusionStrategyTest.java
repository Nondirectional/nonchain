package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class FusionStrategyTest {
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "base");
    private final DocumentVersion key = new DocumentVersion(scope, "book", "1");
    private final SearchResult a = hit(key, 0, 3);
    private final SearchResult b = hit(key, 1, 2);
    private final SearchResult c = hit(key, 2, 1);

    private SearchResult hit(DocumentVersion version, int i, double score) {
        return new SearchResult(new ChunkRef(version, i), new IndexEntry("same", Map.of("page", i + 1)), score);
    }

    @Test
    void supportsBothStrategiesAndDefaultsToEqualWeightRrf() {
        assertEquals(List.of(FusionStrategy.RRF, FusionStrategy.LINEAR), List.of(FusionStrategy.values()));
        assertEquals(new Fusion(FusionStrategy.RRF, 1, 1), Fusion.defaults());
        var result = Fusion.defaults().fuse(List.of(a, b), List.of(c, b));
        assertEquals(List.of(b.ref(), c.ref(), a.ref()), result.stream().map(SearchResult::ref).toList());
        assertEquals(2.0 / 62, result.getFirst().score(), 1e-12);
        assertEquals(1.0 / 61, result.getLast().score(), 1e-12);
        assertEquals(b.entry(), result.getFirst().entry());
        assertThrows(UnsupportedOperationException.class, result::clear);
        assertTrue(Fusion.defaults().fuse(List.of(), List.of()).isEmpty());
    }

    @Test
    void rejectsMissingStrategyOrInvalidWeights() {
        assertThrows(NullPointerException.class, () -> new Fusion(null, 1, 1));
        for (double weight : new double[] { 0, -1, Double.NaN, Double.POSITIVE_INFINITY }) {
            assertThrows(IllegalArgumentException.class, () -> new Fusion(FusionStrategy.RRF, weight, 1));
            assertThrows(IllegalArgumentException.class, () -> new Fusion(FusionStrategy.LINEAR, 1, weight));
        }
        assertThrows(IllegalArgumentException.class, () -> hit(key, 0, Double.NaN));
        assertThrows(IllegalArgumentException.class, () -> hit(key, 0, Double.NEGATIVE_INFINITY));
    }

    @Test
    void linearWeightsAffectOrder() {
        var vectors = List.of(a, b, c);
        var keywords = List.of(c.withScore(100), b.withScore(40), a.withScore(0));
        for (var strategy : FusionStrategy.values()) {
            assertEquals(a.ref(), new Fusion(strategy, 3, 1).fuse(vectors, keywords).getFirst().ref());
            assertEquals(c.ref(), new Fusion(strategy, 1, 3).fuse(vectors, keywords).getFirst().ref());
        }
        var result = new Fusion(FusionStrategy.LINEAR, 3, 1).fuse(vectors, keywords);
        assertEquals(3, result.getFirst().score());
        assertEquals(1.9, result.get(1).score(), 1e-12);
        assertEquals(1, result.getLast().score());
    }

    @Test
    void linearHandlesTiesSingletonsAndWideFiniteRanges() {
        var fusion = new Fusion(FusionStrategy.LINEAR, 1, 1);
        var result = fusion.fuse(List.of(a.withScore(Double.MAX_VALUE), b.withScore(0),
                c.withScore(-Double.MAX_VALUE)), List.of(b));
        assertEquals(b.ref(), result.getFirst().ref());
        assertEquals(1.5, result.getFirst().score(), 1e-12);
        assertEquals(0, result.getLast().score());
        assertEquals(List.of(a.ref(), b.ref()), fusion.fuse(List.of(a, b.withScore(3)), List.of())
                .stream().map(SearchResult::ref).toList());
        assertEquals(1, fusion.fuse(List.of(), List.of(a)).getFirst().score());
    }

    @Test
    void deduplicatesByFullRefAndRejectsAmbiguousSources() {
        var other = hit(new DocumentVersion(scope, "book", "2"), 0, 3);
        var fusion = Fusion.defaults();
        assertEquals(3, fusion.fuse(List.of(a, b), List.of(a, other)).size());
        assertThrows(IllegalArgumentException.class, () -> fusion.fuse(List.of(a, a), List.of()));
        var corrupt = new SearchResult(a.ref(), new IndexEntry("not the same"), 1);
        assertThrows(IllegalArgumentException.class, () -> fusion.fuse(List.of(a), List.of(corrupt)));
        var limited = new SearchResult(a.ref(), new IndexEntry("same"), 3);
        assertThrows(IllegalArgumentException.class, () -> fusion.fuse(List.of(a), List.of(limited)));
    }

    @Test
    void fractionalWeightsAreAppliedByTheConfiguredRetriever() {
        var limits = new RetrievalWindows(2, 2, 2, 2);
        var options = RetrievalOptions.builder().windows(limits)
                .fusion(new Fusion(FusionStrategy.LINEAR, 0.7, 0.3)).build();
        assertEquals(FusionStrategy.LINEAR, options.fusion().strategy());
        assertEquals(0.7, options.fusion().vectorWeight());
        assertEquals(0.3, options.fusion().keywordWeight());
        var index = KnowledgeIndex.builder().store(new InMemoryKnowledgeStore(scope))
                .embeddings((texts, token) -> texts.stream().map(t -> t.equals("policy manual")
                        ? Embedding.of(0, 1)
                        : Embedding.of(1, 0)).toList()).build();
        var refs = index.upsert("book", "1", List.of("other", "policy manual"));
        var ranked = index.retriever().retrieve("policy", options).results();
        assertEquals(refs, ranked.stream().map(SearchResult::ref).toList());
        assertEquals(0.7, ranked.getFirst().score(), 1e-12);
        assertEquals(0.3, ranked.getLast().score(), 1e-12);
    }
}
