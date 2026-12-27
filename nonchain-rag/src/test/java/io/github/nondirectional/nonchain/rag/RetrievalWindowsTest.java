package io.github.nondirectional.nonchain.rag;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RetrievalWindowsTest {
    @Test
    void explicitDefaults() {
        assertEquals(new RetrievalWindows(50, 50, 10, 3), RetrievalWindows.defaults());
    }

    @Test
    void windowsDoNotScaleWithTopK() {
        var windows = new RetrievalWindows(200, 120, 100, 80);
        assertEquals(200, windows.vectorWindow());
        assertEquals(120, windows.keywordWindow());
        assertEquals(100, windows.candidateCount());
        assertEquals(80, windows.topK());
    }

    @Test
    void validatesTopK() {
        for (int k : new int[] { 0, -1, 4 }) {
            assertThrows(IllegalArgumentException.class, () -> new RetrievalWindows(4, 4, 3, k));
        }
    }

    @Test
    void eachLaneMustCoverCandidateCount() {
        for (int limit : new int[] { -1, 0, 2 }) {
            assertThrows(IllegalArgumentException.class, () -> new RetrievalWindows(limit, 5, 3, 1));
            assertThrows(IllegalArgumentException.class, () -> new RetrievalWindows(5, limit, 3, 1));
        }
    }

    @Test
    void equalBoundsAreAllowed() {
        assertEquals(1, new RetrievalWindows(1, 1, 1, 1).topK());
    }

    @Test
    void validatesCandidateLimit() {
        assertThrows(IllegalArgumentException.class, () -> new RetrievalWindows(5, 5, 0, 1));
        assertThrows(IllegalArgumentException.class, () -> new RetrievalWindows(5, 5, -2, 1));
    }

    @Test
    void customizedLanesAndCandidateLimit() {
        var windows = new RetrievalWindows(100, 70, 50, 5);
        assertEquals(100, windows.vectorWindow());
        assertEquals(70, windows.keywordWindow());
        assertEquals(50, windows.candidateCount());
        assertEquals(5, windows.topK());
    }
}
