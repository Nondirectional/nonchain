package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CompositeDocumentSplitterTest {

    @Test
    void split_mergesParentMetadataIntoSecondaryChunks() {
        ParsedDocument document = ParsedDocument.builder(DocumentMetadata.builder()
                        .fileName("guide.md")
                        .format("md")
                        .build())
                .addElement(HeadingElement.builder(1, "章节").build())
                .addElement(TextElement.builder("A。B。").build())
                .build();

        CompositeDocumentSplitter splitter = new CompositeDocumentSplitter(
                new HeaderDocumentSplitter(List.of(1), false),
                RecursiveCharacterSplitter.builder()
                        .chunkSize(2)
                        .chunkOverlap(0)
                        .separators(List.of("。", ""))
                        .build()
        );

        List<TextChunk> chunks = splitter.split(document);

        assertEquals(2, chunks.size());
        assertEquals("章节", chunks.get(0).metadata().get("heading"));
        assertEquals(List.of("章节"), chunks.get(0).metadata().get("headingPath"));
        assertEquals(Integer.valueOf(0), chunks.get(0).metadata().get("chunkIndex"));

        assertEquals("章节", chunks.get(1).metadata().get("heading"));
        assertEquals(List.of("章节"), chunks.get(1).metadata().get("headingPath"));
        assertEquals(Integer.valueOf(1), chunks.get(1).metadata().get("chunkIndex"));
    }

    @Test
    void headingAndParentRemainAssociatedWithTheRightSourceAndPage() {
        var doc = ParsedDocument.builder(DocumentMetadata.builder().fileName("guide").build())
                .addElement(HeadingElement.builder(1, "A").build())
                .addElement(HeadingElement.builder(3, "B").build())
                .addElement(TextElement.builder("abcd").position(new DocumentPosition(1, 1, 0)).build())
                .addElement(HeadingElement.builder(1, "C").build())
                .addElement(TextElement.builder("end").position(new DocumentPosition(2, 1, 0)).build())
                .addElement(ImageElement.builder(new byte[]{1}, "image/png").fileName("fig.png").build())
                .build();
        var splitter = new CompositeDocumentSplitter(new HeaderDocumentSplitter(List.of(1, 3), false),
                RecursiveCharacterSplitter.builder().chunkSize(2).chunkOverlap(0).build());
        var chunks = splitter.split(doc);
        assertEquals(List.of("ab", "cd", "en", "d", ""), chunks.stream().map(TextChunk::content).toList());
        assertEquals(List.of(0, 0, 1, 1, 2), chunks.stream().map(c -> c.metadata().get("parentChunkIndex")).toList());
        assertEquals(List.of(0, 1, 2, 3, 4), chunks.stream().map(c -> c.metadata().get("chunkIndex")).toList());
        assertEquals(List.of("A", "B"), chunks.get(1).metadata().get("headingPath"));
        assertEquals(2, chunks.get(2).metadata().get("page"));
        assertEquals(List.of("C"), chunks.getLast().metadata().get("headingPath"));
        assertEquals("fig.png", chunks.getLast().metadata().get("imageRef"));
        for (var chunk : chunks) {
            assertEquals("guide", chunk.metadata().get("fileName"));
        }
    }

    @Test
    void mergedSectionsDoNotAssignOffsetsToOneHeading() {
        var doc = ParsedDocument.builder(DocumentMetadata.builder().fileName("guide").build())
                .addElement(HeadingElement.builder(1, "H").build())
                .addElement(TextElement.builder("abcd").build())
                .addElement(TextElement.builder("end").position(new DocumentPosition(2, 3, 6)).build()).build();
        var header = new HeaderDocumentSplitter(List.of(1));
        var limit = RecursiveCharacterSplitter.builder().chunkSize(2).chunkOverlap(0).build();
        var split = new CompositeDocumentSplitter(header, limit);
        var chunks = split.split(doc);
        assertEquals(List.of("H\n", "ab", "cd", "en", "d"), chunks.stream().map(TextChunk::content).toList());
        for (var chunk : chunks.subList(0, 3)) {
            assertEquals(0, chunk.metadata().get("firstElementIndex"));
            assertEquals(1, chunk.metadata().get("lastElementIndex"));
            assertEquals(List.of("H"), chunk.metadata().get("headingPath"));
            assertFalse(chunk.metadata().containsKey("elementIndex"));
            assertFalse(chunk.metadata().containsKey("partOffset"));
        }
        assertEquals(2, chunks.getLast().metadata().get("elementIndex"));
        assertEquals(2, chunks.getLast().metadata().get("partOffset"));
        assertEquals(6, chunks.getLast().metadata().get("charOffset"));
        assertFalse(chunks.getLast().metadata().containsKey("firstElementIndex"));
    }
}
