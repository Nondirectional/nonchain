package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class HeaderDocumentSplitterTest {

    @Test
    void split_attachesHeadingMetadataToTextAndAtomicChunks() {
        ParsedDocument document = ParsedDocument.builder(DocumentMetadata.builder()
                        .fileName("guide.md")
                        .format("md")
                        .build())
                .addElement(HeadingElement.builder(1, "第一章").build())
                .addElement(TextElement.builder("章节介绍").build())
                .addElement(HeadingElement.builder(2, "概述").build())
                .addElement(TableElement.builder()
                        .position(DocumentPosition.builder().pageNumber(5).build())
                        .addHeader("键")
                        .addHeader("值")
                        .addRow(Arrays.asList("A", "1"))
                        .build())
                .addElement(TextElement.builder("详细说明").build())
                .build();

        HeaderDocumentSplitter splitter = new HeaderDocumentSplitter(List.of(1, 2), false);
        List<TextChunk> chunks = splitter.split(document);

        assertEquals(3, chunks.size());

        assertEquals(ElementType.TEXT, chunks.get(0).elementType());
        assertEquals("第一章", chunks.get(0).metadata().get("heading"));
        assertEquals(1, chunks.get(0).metadata().get("headingLevel"));
        assertEquals(List.of("第一章"), chunks.get(0).metadata().get("headingPath"));

        assertEquals(ElementType.TABLE, chunks.get(1).elementType());
        assertEquals("概述", chunks.get(1).metadata().get("heading"));
        assertEquals(2, chunks.get(1).metadata().get("headingLevel"));
        assertEquals(List.of("第一章", "概述"), chunks.get(1).metadata().get("headingPath"));
        assertEquals(Integer.valueOf(5), chunks.get(1).metadata().get("page"));

        assertEquals(ElementType.TEXT, chunks.get(2).elementType());
        assertEquals("概述", chunks.get(2).metadata().get("heading"));
        assertEquals(List.of("第一章", "概述"), chunks.get(2).metadata().get("headingPath"));
    }

    @Test
    void combinesUnlocatedSectionTextAndKeepsLocatedElementsSeparate() {
        var doc = ParsedDocument.builder(DocumentMetadata.builder().build())
                .addElement(HeadingElement.builder(1, "Title").build())
                .addElement(TextElement.builder("a").build())
                .addElement(TextElement.builder("b").build())
                .addElement(TextElement.builder("c").position(new DocumentPosition(1, 5, null)).build())
                .addElement(TextElement.builder("d").position(new DocumentPosition(2, 5, null)).build()).build();
        var chunks = new HeaderDocumentSplitter(List.of(1)).split(doc);
        assertEquals(List.of("Title\na\nb", "c", "d"), chunks.stream().map(TextChunk::content).toList());
        assertEquals(2, chunks.getLast().metadata().get("page"));
        assertEquals(2, chunks.getLast().metadata().get("chunkIndex"));
    }
}
