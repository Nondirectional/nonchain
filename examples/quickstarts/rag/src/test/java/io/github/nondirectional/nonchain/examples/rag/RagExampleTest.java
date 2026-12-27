package io.github.nondirectional.nonchain.examples.rag;

import io.github.nondirectional.nonchain.rag.KnowledgeScope;
import io.github.nondirectional.nonchain.rag.RagAnswer;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RagExampleTest {
    @Test
    void retriesOneVersionAndResolvesThreeRerankedSources() throws Exception {
        var demo = Handbook.run(false);
        assertEquals(RagAnswer.Status.ANSWERED, demo.answer().status());
        assertEquals("在前台登记", demo.answer().text());
        assertEquals(1, demo.answerCalls());
        assertEquals(List.of(10), demo.candidateCounts());
        assertEquals(12, demo.chunks().size());
        assertEquals(demo.chunks().size(), demo.saved());
        assertEquals(demo.version(), demo.retried());
        var refs = demo.answer().sources();
        assertEquals(3, refs.size());
        assertEquals(demo.version().getFirst(), refs.getFirst());
        assertEquals(0, refs.getFirst().chunkIndex());
        assertEquals("访客须在前台登记", demo.resolved().getFirst());
        assertEquals(demo.ranked().subList(0, 3), demo.resolved());
        assertEquals(3, refs.stream().distinct().count());
        for (int i = 0; i < refs.size(); i++) {
            var ref = refs.get(i);
            assertEquals(new KnowledgeScope("acme", "visitor"), ref.scope());
            assertEquals("handbook", ref.documentId());
            assertEquals("v1", ref.version());
            assertEquals(demo.chunks().get(ref.chunkIndex()), demo.resolved().get(i));
        }
    }

    @Test
    void matchingDataInAnotherLibraryDoesNotTriggerAnAnswer() throws Exception {
        var demo = Handbook.run(true);
        assertEquals(12, demo.saved());
        assertEquals(RagAnswer.Status.NO_MATCH, demo.answer().status());
        assertEquals("", demo.answer().text());
        assertTrue(demo.answer().sources().isEmpty());
        assertTrue(demo.candidateCounts().isEmpty());
        assertEquals(0, demo.answerCalls());
    }
}
