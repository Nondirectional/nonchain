package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ContextExpansionResultTest {
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "policies");
    private final DocumentVersion key = new DocumentVersion(scope, "handbook", "1");
    private final InMemoryKnowledgeStore store = new InMemoryKnowledgeStore(scope);
    private final KnowledgeIndex index = KnowledgeIndex.builder().store(store)
            .embeddings((texts, token) -> texts.stream().map(t -> Embedding.of(1)).toList()).build();

    private SearchResult hit(int position) {
        return new SearchResult(new ChunkRef(key, position), new IndexEntry("entry " + position), 0);
    }

    @Test
    void keepsBoundsAndFlags() {
        var refs = index.upsert("handbook", "1", List.of("a", "b", "c", "d", "e"));
        index.upsert("handbook", "2", List.of("private", "other", "version"));
        var result = store.expand(new ContextExpansionRequest(refs.get(2), 1, 1, false));
        assertEquals(List.of("b", "d"), result.chunks().stream().map(r -> r.entry().text()).toList());
        assertEquals(1, result.startChunkIndex());
        assertEquals(3, result.endChunkIndex());
        assertTrue(result.hasPrevious());
        assertTrue(result.hasNext());
        var all = store.expand(new ContextExpansionRequest(refs.get(2), Integer.MAX_VALUE, Integer.MAX_VALUE));
        assertEquals(refs, all.chunks().stream().map(SearchResult::ref).toList());
        assertFalse(all.hasPrevious());
        assertFalse(all.hasNext());
        assertEquals(0, all.startChunkIndex());
        assertEquals(4, all.endChunkIndex());
        var tail = store.expand(new ContextExpansionRequest(refs.getLast(), 1, 0));
        assertEquals(3, tail.startChunkIndex());
        assertEquals(4, tail.endChunkIndex());
        assertTrue(tail.hasPrevious());
        assertFalse(tail.hasNext());
        var head = store.expand(new ContextExpansionRequest(refs.getFirst(), 0, 1));
        assertFalse(head.hasPrevious());
        assertTrue(head.hasNext());
    }

    @Test
    void snapshotsChunks() {
        var mutable = new ArrayList<>(List.of(hit(0)));
        var response = new ContextExpansionResult(mutable, 0, 0, false, true);
        mutable.clear();
        assertEquals(List.of(hit(0)), response.chunks());
        assertThrows(UnsupportedOperationException.class, () -> response.chunks().clear());
    }

    @Test
    void emptyHasNoBounds() {
        var refs = index.upsert("handbook", "1", List.of("solo"));
        var result = store.expand(new ContextExpansionRequest(refs.getFirst(), 1, 1, false));
        assertTrue(result.chunks().isEmpty());
        assertNull(result.startChunkIndex());
        assertNull(result.endChunkIndex());
        assertFalse(result.hasPrevious());
        assertFalse(result.hasNext());
    }

    @Test
    void rejectsInvalidChunksOrRanges() {
        var two = List.of(hit(1), hit(2));
        assertThrows(NullPointerException.class,
                () -> new ContextExpansionResult(Arrays.asList(hit(1), null), 1, 2, true, false));
        assertThrows(IllegalArgumentException.class, () -> new ContextExpansionResult(two, -1, 2, true, false));
        assertThrows(IllegalArgumentException.class, () -> new ContextExpansionResult(two, 1, -2, true, false));
        assertThrows(IllegalArgumentException.class, () -> new ContextExpansionResult(two, 2, 1, true, false));
        assertThrows(IllegalArgumentException.class, () -> new ContextExpansionResult(two, 0, 2, true, false));
        assertThrows(IllegalArgumentException.class, () -> new ContextExpansionResult(two, null, 2, true, false));
        assertThrows(IllegalArgumentException.class,
                () -> new ContextExpansionResult(List.of(), 0, 1, false, false));
        assertThrows(IllegalArgumentException.class,
                () -> new ContextExpansionResult(List.of(hit(0), hit(0)), 0, 0, false, false));
        var wrong = new SearchResult(new ChunkRef(new DocumentVersion(scope, "other", "1"), 1),
                new IndexEntry("b"), 0);
        assertThrows(IllegalArgumentException.class,
                () -> new ContextExpansionResult(List.of(hit(0), wrong), 0, 1, false, false));
    }

    @Test
    void requiresVisibleCenterInTheExactVersion() {
        var center = new ContextExpansionRequest(new ChunkRef(key, 0), 1, 1);
        assertThrows(IllegalArgumentException.class, () -> store.expand(center));
        index.upsert("handbook", "1", List.of("first"));
        assertThrows(IllegalArgumentException.class, () -> store.expand(
                new ContextExpansionRequest(new ChunkRef(key, 1), 1, 1)));
        var wrong = new KnowledgeScope("other", "policies");
        assertThrows(IllegalArgumentException.class, () -> new InMemoryKnowledgeStore(wrong).expand(center));
        var foreign = new KnowledgeStore() {
            public KnowledgeScope scope() { return scope; }
            public IndexedDocument putIfAbsent(IndexedDocument document) { return fail(); }
            public Optional<IndexedDocument> find(DocumentVersion ignored) { return store.find(key); }
        };
        var missing = new DocumentVersion(scope, "handbook", "2");
        assertThrows(IllegalStateException.class,
                () -> foreign.expand(new ContextExpansionRequest(new ChunkRef(missing, 0), 0, 0)));
    }
}
