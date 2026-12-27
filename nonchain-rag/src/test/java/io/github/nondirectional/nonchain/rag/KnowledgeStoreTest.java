package io.github.nondirectional.nonchain.rag;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class KnowledgeStoreTest {
    private final InMemoryKnowledgeStore.Database db = new InMemoryKnowledgeStore.Database();
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "kb");
    private final InMemoryKnowledgeStore store = db.open(scope);

    private static IndexedDocument document(DocumentVersion key, String text, float... vector) {
        var entry = new IndexEntry(text, Map.of("tenantId", "other", "knowledgeBaseId", "other"));
        return new IndexedDocument(key, List.of(IndexedChunk.fromVector(new ChunkRef(key, 0), entry, vector)));
    }

    @Test
    void firstWriterWinsAndReadersShareTheWinnerAcrossViews() {
        var key = new DocumentVersion(scope, "doc", "v1");
        var first = document(key, "first", 1, 2);
        assertEquals(scope, store.scope());
        assertTrue(store.find(key).isEmpty());
        assertEquals(first, store.putIfAbsent(first));
        var view = db.open(new KnowledgeScope("tenant", "kb"));
        assertEquals(first, view.putIfAbsent(document(key, "first", 2, 1)));
        assertEquals(first, view.putIfAbsent(document(key, "different", 2, 1)));
        assertEquals(first, view.find(key).orElseThrow());
        assertEquals(first, store.find(key).orElseThrow());
        assertTrue(new InMemoryKnowledgeStore(scope).find(key).isEmpty());
    }

    @Test
    void authorityIsFixedByTheViewEvenWithMisleadingMetadata() {
        var key = new DocumentVersion(scope, "doc", "v1");
        var original = document(key, "only here", 1);
        store.putIfAbsent(original);
        for (var other : List.of(new KnowledgeScope("other", "kb"), new KnowledgeScope("tenant", "other"))) {
            var otherView = db.open(other);
            var otherKey = new DocumentVersion(other, "doc", "v1");
            assertTrue(otherView.find(otherKey).isEmpty());
            var otherDoc = document(otherKey, "other view", -1, 0);
            assertThrows(IllegalArgumentException.class, () -> store.putIfAbsent(otherDoc));
            assertThrows(IllegalArgumentException.class, () -> store.find(otherKey));
            assertThrows(IllegalArgumentException.class, () -> otherView.find(key));
            assertThrows(IllegalArgumentException.class, () -> otherView.putIfAbsent(original));
            assertTrue(otherView.find(otherKey).isEmpty());
            assertEquals(otherDoc, otherView.putIfAbsent(otherDoc));
            assertEquals(otherDoc, otherView.find(otherKey).orElseThrow());
            assertEquals(original, store.find(key).orElseThrow());
        }
    }

    @Test
    void allVersionsInAScopeUseOneDimensionAndCanBeReadIndependently() {
        var first = document(new DocumentVersion(scope, "doc", "v1"), "one", 1);
        var second = document(new DocumentVersion(scope, "doc", "v2"), "two", 2);
        var third = document(new DocumentVersion(scope, "doc2", "v1"), "three", -1);
        store.putIfAbsent(first);
        assertThrows(IllegalArgumentException.class, () -> db.open(scope)
                .putIfAbsent(document(second.key(), "wrong", 1, 0)));
        assertTrue(store.find(second.key()).isEmpty());
        store.putIfAbsent(second);
        store.putIfAbsent(third);
        for (var document : List.of(first, second, third)) {
            assertEquals(document, store.find(document.key()).orElseThrow());
        }
    }

    @Test
    void failsFastOnMissingScopeOrDocument() {
        assertThrows(NullPointerException.class, () -> db.open(null));
        assertThrows(NullPointerException.class, () -> new InMemoryKnowledgeStore(null));
        assertThrows(NullPointerException.class, () -> store.putIfAbsent(null));
        assertThrows(NullPointerException.class, () -> store.find(null));
    }
}
