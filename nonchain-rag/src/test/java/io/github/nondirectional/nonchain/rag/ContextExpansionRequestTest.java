package io.github.nondirectional.nonchain.rag;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ContextExpansionRequestTest {
    private final KnowledgeScope scope = new KnowledgeScope("company", "policies");
    private final DocumentVersion key = new DocumentVersion(scope, "book", "v3");
    private final ChunkRef center = new ChunkRef(key, 4);

    @Test
    void includesCenterByDefault() {
        var request = new ContextExpansionRequest(center);
        assertEquals(center, request.center());
        assertEquals(scope, request.center().scope());
        assertEquals(0, request.before());
        assertEquals(0, request.after());
        assertTrue(request.includeCenter());
    }

    @Test
    void preservesScopeAndBothWindows() {
        var request = new ContextExpansionRequest(center, 3, 5, false);
        assertEquals(scope, request.center().scope());
        assertEquals(key, request.center().document());
        assertEquals(4, request.center().chunkIndex());
        assertEquals(3, request.before());
        assertEquals(5, request.after());
        assertFalse(request.includeCenter());
    }

    @Test
    void requiresDocumentAndScope() {
        assertThrows(NullPointerException.class, () -> new ContextExpansionRequest(null, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new DocumentVersion(scope, " ", "v3"));
        assertThrows(IllegalArgumentException.class, () -> new KnowledgeScope("company", " "));
    }

    @Test
    void rejectsNegativeIndicesOrWindows() {
        assertThrows(IllegalArgumentException.class, () -> new ChunkRef(key, -1));
        assertThrows(IllegalArgumentException.class, () -> new ContextExpansionRequest(center, -1, 2));
        assertThrows(IllegalArgumentException.class, () -> new ContextExpansionRequest(center, 2, -1));
    }

    @Test
    void excludesCenterOnlyWithNonEmptyWindow() {
        assertThrows(IllegalArgumentException.class, () -> new ContextExpansionRequest(center, 0, 0, false));
    }
}
