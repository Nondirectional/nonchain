package io.github.nondirectional.nonchain.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class RetrievalModeTest {
    @Test
    void modeOrder() {
        assertEquals(List.of(RetrievalMode.BM25, RetrievalMode.KNN, RetrievalMode.HYBRID),
                List.of(RetrievalMode.values()));
    }
}
