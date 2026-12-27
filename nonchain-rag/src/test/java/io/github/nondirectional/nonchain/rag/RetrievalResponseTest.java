package io.github.nondirectional.nonchain.rag;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class RetrievalResponseTest {
    private final DocumentVersion key = new DocumentVersion(new KnowledgeScope("tenant", "base"), "doc", "v1");
    private final SearchResult first = new SearchResult(new ChunkRef(key, 0), new IndexEntry("a"), 0.1);
    private final SearchResult second = new SearchResult(new ChunkRef(key, 1), new IndexEntry("b"), 0.2);

    @Test
    void compactByDefault() {
        var compact = new RetrievalResponse(List.of(first));
        assertEquals(1, compact.results().size());
        assertTrue(compact.diagnostics().isEmpty());
    }

    @Test
    void diagnosticsAreTopLevel() {
        var data = new RetrievalDiagnostics(RetrievalWindows.defaults(), RetrievalDiagnostics.FusionLocation.CLIENT,
                1, 0, 1, 1, 13, List.of("scope"), List.of("vector"));
        var response = new RetrievalResponse(List.of(first), Optional.of(data));
        assertEquals(Optional.of(data), response.diagnostics());
        assertEquals(first, response.results().getFirst());
        assertThrows(IllegalArgumentException.class, () -> new RetrievalResponse(List.of(), Optional.of(data)));
    }

    @Test
    void preservesOrder() {
        var response = new RetrievalResponse(List.of(first, second));
        assertEquals(List.of(first, second), response.results());
    }

    @Test
    void snapshotsResults() {
        var mutable = new ArrayList<>(List.of(second, first));
        var response = new RetrievalResponse(mutable);
        mutable.clear();
        assertEquals(List.of(second, first), response.results());
        assertThrows(UnsupportedOperationException.class, () -> response.results().clear());
    }

    @Test
    void updatedSnapshotDoesNotChangePriorResults() {
        var original = new RetrievalResponse(List.of(first));
        var next = new RetrievalResponse(List.of(second));
        assertEquals(List.of(second), next.results());
        assertEquals(List.of(first), original.results());
    }

    @Test
    void nullElementsAreRejected() {
        assertThrows(NullPointerException.class, () -> new RetrievalResponse(Arrays.asList(first, null)));
    }

    @Test
    void emptyIsRepresentable() {
        var empty = new RetrievalResponse(List.of());
        assertTrue(empty.results().isEmpty());
        assertTrue(empty.diagnostics().isEmpty());
    }

    @Test
    void emptyDoesNotReuseEarlierResults() {
        var original = new RetrievalResponse(List.of(second));
        var next = new RetrievalResponse(List.of());
        assertTrue(next.results().isEmpty());
        assertEquals(List.of(second), original.results());
    }
}
