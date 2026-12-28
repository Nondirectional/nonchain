package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.RerankModel.Score;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class RerankerTest {
    private final Reranker unused = Reranker.of((query, texts, n) -> fail("unexpected service call"));
    private final DocumentVersion key = new DocumentVersion(new KnowledgeScope("tenant", "base"), "doc", "v1");

    private SearchResult hit(int i) {
        return new SearchResult(new ChunkRef(key, i), new IndexEntry("same", Map.of("index", i)), 10 - i);
    }

    @Test
    void rejectsNullQuery() {
        assertThrows(IllegalArgumentException.class, () -> unused.rerank(null, List.of(hit(0))));
    }

    @Test
    void rejectsBlankQuery() {
        assertThrows(IllegalArgumentException.class, () -> unused.rerank("   ", List.of(hit(0))));
    }

    @Test
    void rejectsUnpairedSurrogatesBeforeSendingAndPreservesSupplementaryCharacters() {
        for (var invalid : List.of("query \uD83D", "query \uDD0D")) {
            assertThrows(IllegalArgumentException.class, () -> unused.rerank(invalid, List.of(hit(0))));
        }
        String valid = "query \uD83D\uDD0D";
        var ranker = Reranker.of((query, texts, n) -> {
            assertEquals(valid, query);
            return List.of(new Score(0, 1));
        });
        assertEquals(List.of(hit(0).withScore(1)), ranker.rerank(valid, List.of(hit(0))));
    }

    @Test
    void emptySkipsService() {
        assertTrue(unused.rerank("query", List.of()).isEmpty());
    }

    @Test
    void nullSkipsService() {
        assertTrue(unused.rerank("query", null).isEmpty());
    }

    @Test
    void mapsByOriginalPositionEvenWhenTextsRepeat() {
        var candidates = new ArrayList<>(List.of(hit(0), hit(1), hit(2)));
        var service = Reranker.of((query, texts, n) -> {
            assertEquals("query", query);
            assertEquals(List.of("same", "same", "same"), texts);
            assertThrows(UnsupportedOperationException.class, texts::clear);
            assertEquals(3, n);
            candidates.clear();
            return List.of(new Score(-1, 1), new Score(2, 0.8), new Score(3, 0.9), new Score(2, 0.7),
                    new Score(0, 0.85));
        });
        var result = service.rerank("query", candidates);
        assertEquals(List.of(hit(2).withScore(0.8), hit(0).withScore(0.85)), result);
        assertThrows(UnsupportedOperationException.class, result::clear);
    }

    @Test
    void invalidInputsAndServiceFailuresDoNotBecomeSuccessfulResults() {
        assertThrows(NullPointerException.class, () -> Reranker.of(null));
        assertThrows(IllegalArgumentException.class, () -> unused.rerank("q", List.of(hit(0), hit(0))));
        var outage = new RuntimeException("offline");
        var broken = Reranker.of((query, texts, n) -> { throw outage; });
        assertSame(outage, assertThrows(RuntimeException.class, () -> broken.rerank("q", List.of(hit(0)))));
        var missing = Reranker.of((query, texts, n) -> null);
        assertThrows(IllegalStateException.class, () -> missing.rerank("q", List.of(hit(0))));
    }

    @Test
    void rejectsMixedScopesAndMalformedScores() {
        var other = new DocumentVersion(new KnowledgeScope("other", "base"), "doc", "v1");
        var foreign = new SearchResult(new ChunkRef(other, 0), new IndexEntry("secret"), 1);
        assertThrows(IllegalArgumentException.class, () -> unused.rerank("q", List.of(hit(0), foreign)));
        var broken = Reranker.of((q, texts, n) -> java.util.Arrays.asList(new Score(0, 1), null));
        assertThrows(IllegalStateException.class, () -> broken.rerank("q", List.of(hit(0))));
    }
}
