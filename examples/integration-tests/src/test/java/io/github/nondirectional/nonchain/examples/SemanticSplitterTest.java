package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.document.*;
import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.model.EmbeddingModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class SemanticSplitterTest {
    private final EmbeddingModel model = (texts, cancellation) -> texts.stream()
            .map(s -> s.contains("丙") || s.contains("丁") ? Embedding.of(0, 1) : Embedding.of(1, 0)).toList();

    @Test
    void split_breaksAtSemanticBoundary() {
        var chunks = new SemanticSplitter(model, 1, 0.5, 0).split(ParsedDocument.fromText("甲。乙。丙。丁。"));
        assertEquals(List.of("甲。乙。", "丙。丁。"), chunks.stream().map(TextChunk::content).toList());
        assertEquals(List.of(0, 4), chunks.stream().map(c -> c.metadata().get("partOffset")).toList());
    }

    @Test
    void build_negativeMaxChunkSize_throwsException() {
        assertThrows(IllegalArgumentException.class, () -> new SemanticSplitter(model, 1, 0.5, -1));
    }

    @Test
    void batchesDoNotCrossAtomicElementsAndLongGroupsAreSplit() {
        var doc = ParsedDocument.builder(new DocumentMetadata("book", "md", null, Map.of("version", "v1")))
                .addElement(TextElement.builder("甲。乙。丙。丁。").position(new DocumentPosition(2, 4, null)).build())
                .addElement(CodeBlockElement.builder("1234").build())
                .addElement(TextElement.builder("A. B.").build()).build();
        var chunks = new SemanticSplitter(model, 2, 0.5, 3).split(doc);
        assertEquals(List.of("甲。", "乙。", "丙。", "丁。", "1234", "A.", " B."),
                chunks.stream().map(TextChunk::content).toList());
        assertEquals(ElementType.CODE_BLOCK, chunks.get(4).elementType());
        assertEquals(true, chunks.get(4).metadata().get("oversized"));
        assertEquals(2, chunks.get(2).metadata().get("page"));
        assertEquals(6, chunks.getLast().metadata().get("chunkIndex"));
        assertEquals("v1", chunks.getLast().metadata().get("version"));
    }

    @Test
    void malformedEmbeddingBatchesAreRejected() {
        for (var batch : List.of(List.of(Embedding.of(1)), List.of(Embedding.of(1), Embedding.of(1, 2)),
                List.of(Embedding.of(1), Embedding.of(0)))) {
            var splitter = new SemanticSplitter((texts, cancellation) -> batch, 1, 0.5, 0);
            assertThrows(IllegalStateException.class, () -> splitter.split("甲。乙。"));
        }
        assertThrows(IllegalArgumentException.class, () -> new SemanticSplitter(model, 0, 0.5, 10));
        assertThrows(IllegalArgumentException.class, () -> new SemanticSplitter(model, 1, Double.NaN, 10));
    }

    @Test
    void offsetsFollowOriginalWhitespace() {
        var chunks = new SemanticSplitter(model, 1, 0.5, 0).split(" 甲。\n丙。 ");
        assertEquals(List.of(" 甲。", "\n丙。 "), chunks.stream().map(TextChunk::content).toList());
        assertEquals(3, chunks.getLast().metadata().get("partOffset"));
    }
}
