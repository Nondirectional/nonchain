package io.github.nondirectional.nonchain.rag;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static io.github.nondirectional.nonchain.rag.RagAnswer.Status.*;
import static org.junit.jupiter.api.Assertions.*;

class RagAnswerTest {
    private final KnowledgeScope scope = new KnowledgeScope("private-tenant", "policy");
    private final ChunkRef first = new ChunkRef(new DocumentVersion(scope, "private-doc", "v1"), 0);

    @Test
    void answeredSnapshotsTheActualCitationsWithoutPrintingBusinessData() {
        var refs = new ArrayList<>(List.of(first));
        var answer = new RagAnswer(ANSWERED, "private-reply", refs);
        refs.clear();
        assertEquals(ANSWERED, answer.status());
        assertEquals("private-reply", answer.text());
        assertEquals(List.of(first), answer.sources());
        assertThrows(UnsupportedOperationException.class, () -> answer.sources().clear());
        assertFalse(answer.toString().contains("private"));
    }

    @Test
    void noMatchNeverIncludesAReplyOrSources() {
        var result = new RagAnswer(NO_MATCH, "", List.of());
        assertTrue(result.text().isEmpty());
        assertTrue(result.sources().isEmpty());
        assertThrows(IllegalArgumentException.class, () -> new RagAnswer(NO_MATCH, " ", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new RagAnswer(NO_MATCH, "", List.of(first)));
    }

    @Test
    void requiresACompleteTextAndDistinctReferencesInOneScope() {
        var foreign = new ChunkRef(new DocumentVersion(new KnowledgeScope("another", "policy"), "x", "v1"), 1);
        assertThrows(IllegalArgumentException.class, () -> new RagAnswer(ANSWERED, "ok", List.of()));
        assertThrows(IllegalArgumentException.class, () -> new RagAnswer(ANSWERED, "ok", List.of(first, first)));
        assertThrows(IllegalArgumentException.class, () -> new RagAnswer(ANSWERED, "ok", List.of(first, foreign)));
        for (String invalid : List.of("", "  ", "\uD800")) {
            assertThrows(IllegalArgumentException.class, () -> new RagAnswer(ANSWERED, invalid, List.of(first)));
        }
        assertThrows(NullPointerException.class, () -> new RagAnswer(null, "", List.of()));
        assertThrows(NullPointerException.class, () -> new RagAnswer(NO_MATCH, null, List.of()));
        assertThrows(NullPointerException.class, () -> new RagAnswer(NO_MATCH, "", null));
    }
}
