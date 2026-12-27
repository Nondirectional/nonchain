package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class IndexedDocumentTest {
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "handbook");
    private final DocumentVersion key = new DocumentVersion(scope, "intro", "v1");

    @Test
    void identityUsesStructuredFieldsAndDoesNotRewriteUserKeys() {
        assertNotEquals(new KnowledgeScope("a:b", "c"), new KnowledgeScope("a", "b:c"));
        assertNotEquals(new DocumentVersion(scope, "a:b", "c"), new DocumentVersion(scope, "a", "b:c"));
        assertNotEquals(key, new DocumentVersion(scope, "intro ", "v1"));
        var ref = new ChunkRef(key, 0);
        assertEquals(scope, ref.scope());
        assertEquals("intro", ref.documentId());
        assertEquals("v1", ref.version());
        assertNotEquals(ref, new ChunkRef(key, 1));
        assertEquals(ref, new ChunkRef(new DocumentVersion(new KnowledgeScope("tenant", "handbook"),
                "intro", "v1"), 0));
    }

    @Test
    void requiresCompleteKeysNonNegativePositionsAndWellFormedUnicode() {
        assertThrows(NullPointerException.class, () -> new KnowledgeScope(null, "kb"));
        assertThrows(NullPointerException.class, () -> new DocumentVersion(null, "doc", "v"));
        assertThrows(NullPointerException.class, () -> new ChunkRef(null, 1));
        assertThrows(IllegalArgumentException.class, () -> new ChunkRef(key, -1));
        for (var bad : List.of("", " \u3000\n", "\uD800", "x\uDD00y")) {
            assertThrows(IllegalArgumentException.class, () -> new KnowledgeScope(bad, "kb"));
            assertThrows(IllegalArgumentException.class, () -> new KnowledgeScope("t", bad));
            assertThrows(IllegalArgumentException.class, () -> new DocumentVersion(scope, bad, "v"));
            assertThrows(IllegalArgumentException.class, () -> new DocumentVersion(scope, "d", bad));
            assertThrows(IllegalArgumentException.class, () -> new IndexEntry(bad));
            assertThrows(IllegalArgumentException.class, () -> new IndexEntry("hi", Map.of(bad, true)));
        }
        assertEquals(" 😄 ", new IndexEntry(" 😄 ").text());
    }

    @Test
    void metadataIsAnImmutableSnapshotOfScalarValues() {
        var metadata = new HashMap<String, Object>();
        metadata.put("line", 2);
        metadata.put("fileName", "intro.md");
        metadata.put("page", 1L);
        metadata.put("visible", true);
        metadata.put("rank", 0.8);
        var entry = new IndexEntry("a", metadata);
        assertEquals(metadata, entry.metadata());
        metadata.clear();
        assertEquals(5, entry.metadata().size());
        assertThrows(UnsupportedOperationException.class, () -> entry.metadata().clear());
        for (Object invalid : List.of(List.of(1), new StringBuilder(), Double.NaN, Double.NEGATIVE_INFINITY,
                "\uD801", new int[2])) {
            assertThrows(IllegalArgumentException.class, () -> new IndexEntry("a", Map.of("field", invalid)));
        }
        metadata.put("field", null);
        assertThrows(NullPointerException.class, () -> new IndexEntry("a", metadata));
    }

    @Test
    void vectorsAreFiniteNonzeroAndCopiedInBothDirections() {
        var entry = new IndexEntry("a");
        var ref = new ChunkRef(key, 0);
        var input = new float[] { 0, -1 };
        var chunk = IndexedChunk.fromVector(ref, entry, input);
        input[0] = 2;
        chunk.vector()[1] = 0;
        assertArrayEquals(new float[] { 0, -1 }, chunk.vector());
        assertEquals(new IndexedChunk(ref, entry, Embedding.of(0, -1)), chunk);
        assertEquals(2, chunk.dimensions());
        for (float[] invalid : List.of(new float[0], new float[] { 0, -0f }, new float[] { 1, Float.NaN },
                new float[] { Float.POSITIVE_INFINITY })) {
            assertThrows(IllegalArgumentException.class, () -> IndexedChunk.fromVector(ref, entry, invalid));
        }
        assertThrows(NullPointerException.class, () -> new IndexedChunk(ref, entry, null));
        assertThrows(NullPointerException.class, () -> new IndexedChunk(ref, null, Embedding.of(1)));
    }

    private IndexedChunk chunk(int i, float... values) {
        return IndexedChunk.fromVector(new ChunkRef(key, i), new IndexEntry("same"), values);
    }

    @Test
    void requiresOneNonEmptyOrderedVersionOfConsistentDimensions() {
        var a = chunk(0, 1, 0);
        var b = chunk(1, -1, 2);
        assertThrows(IllegalArgumentException.class, () -> new IndexedDocument(key, List.of()));
        assertThrows(IllegalArgumentException.class, () -> new IndexedDocument(key, List.of(a, a)));
        assertThrows(IllegalArgumentException.class, () -> new IndexedDocument(key, List.of(a, chunk(2, 1, 0))));
        assertThrows(IllegalArgumentException.class, () -> new IndexedDocument(key, List.of(b, a)));
        assertThrows(IllegalArgumentException.class, () -> new IndexedDocument(key, List.of(a, chunk(1, 1))));
        var other = new DocumentVersion(scope, "intro", "v2");
        assertThrows(IllegalArgumentException.class, () -> new IndexedDocument(other, List.of(a)));
        var mutable = new ArrayList<>(List.of(a, b));
        var document = new IndexedDocument(key, mutable);
        mutable.clear();
        assertEquals(List.of(a, b), document.chunks());
        assertEquals(2, document.dimensions());
        assertThrows(UnsupportedOperationException.class, () -> document.chunks().removeFirst());
    }

    @Test
    void defaultDiagnosticsDoNotIncludeContentOrIdentifiers() {
        var entry = new IndexEntry("private text", Map.of("field", "private url"));
        var ref = new ChunkRef(key, 0);
        var chunk = IndexedChunk.fromVector(ref, entry, new float[] { 1 });
        for (Object value : List.of(scope, key, ref, entry, chunk, new IndexedDocument(key, List.of(chunk)))) {
            for (var secret : List.of("tenant", "handbook", "intro", "private")) {
                assertFalse(value.toString().contains(secret));
            }
        }
    }
}
