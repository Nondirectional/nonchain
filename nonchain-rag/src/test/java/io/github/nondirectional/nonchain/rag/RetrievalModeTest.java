package io.github.nondirectional.nonchain.rag;

import org.junit.jupiter.api.Test;

import java.util.EnumSet;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RetrievalModeTest {
    @Test
    void supportedModes() {
        assertEquals(EnumSet.of(RetrievalMode.BM25, RetrievalMode.KNN, RetrievalMode.HYBRID),
                EnumSet.allOf(RetrievalMode.class));
    }
}
