package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;

import java.util.Arrays;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RecursiveCharacterSplitterTest {

    private final DocumentMetadata metadata = DocumentMetadata.builder()
            .fileName("test.md")
            .format("md")
            .build();

    @Test
    void split_keepsSeparatorWithoutDuplication() {
        RecursiveCharacterSplitter splitter = RecursiveCharacterSplitter.builder()
                .chunkSize(4)
                .chunkOverlap(0)
                .separators(List.of("。", ""))
                .keepSeparator(true)
                .build();

        List<TextChunk> chunks = splitter.split("A。B");

        assertEquals(1, chunks.size());
        assertEquals("A。B", chunks.get(0).content());
    }

    @Test
    void split_preservesAtomicElementsAndMetadata() {
        ParsedDocument document = ParsedDocument.builder(metadata)
                .addElement(TextElement.builder("前文").build())
                .addElement(TableElement.builder()
                        .position(DocumentPosition.builder().pageNumber(2).build())
                        .putMetadata("source", "table-1")
                        .addHeader("姓名")
                        .addHeader("城市")
                        .addRow(Arrays.asList("张三", "北京"))
                        .build())
                .addElement(CodeBlockElement.builder("System.out.println(\"ok\");")
                        .language("java")
                        .build())
                .addElement(ImageElement.builder(new byte[]{1}, "image/png")
                        .fileName("img-1.png")
                        .position(DocumentPosition.builder().pageNumber(3).build())
                        .build())
                .addElement(TextElement.builder("后文").build())
                .build();

        RecursiveCharacterSplitter splitter = RecursiveCharacterSplitter.builder()
                .chunkSize(100)
                .chunkOverlap(0)
                .build();

        List<TextChunk> chunks = splitter.split(document);

        assertEquals(5, chunks.size());

        assertEquals(ElementType.TEXT, chunks.get(0).elementType());
        assertEquals(Integer.valueOf(0), chunks.get(0).metadata().get("chunkIndex"));

        assertEquals(ElementType.TABLE, chunks.get(1).elementType());
        assertTrue(chunks.get(1).content().contains("| 姓名 | 城市 |"));
        assertEquals("table-1", chunks.get(1).metadata().get("source"));
        assertEquals(Integer.valueOf(2), chunks.get(1).metadata().get("page"));
        assertEquals(Integer.valueOf(1), chunks.get(1).metadata().get("chunkIndex"));

        assertEquals(ElementType.CODE_BLOCK, chunks.get(2).elementType());
        assertEquals("java", chunks.get(2).metadata().get("language"));
        assertEquals(Integer.valueOf(2), chunks.get(2).metadata().get("chunkIndex"));

        assertEquals(ElementType.IMAGE, chunks.get(3).elementType());
        assertEquals("", chunks.get(3).content());
        assertEquals("img-1.png", chunks.get(3).metadata().get("imageRef"));
        assertEquals(Integer.valueOf(3), chunks.get(3).metadata().get("page"));
        assertEquals(Integer.valueOf(3), chunks.get(3).metadata().get("chunkIndex"));

        assertEquals(ElementType.TEXT, chunks.get(4).elementType());
        assertEquals("后文", chunks.get(4).content());
        assertEquals(Integer.valueOf(4), chunks.get(4).metadata().get("chunkIndex"));
    }

    @Test
    void build_overlapNotSmallerThanChunkSize_throwsException() {
        assertThrows(IllegalArgumentException.class, () -> {
            RecursiveCharacterSplitter.builder()
                    .chunkSize(10)
                    .chunkOverlap(10)
                    .build();
        });
    }

    @Test
    void split_oversizedAtomicElement_marksOversized() {
        ParsedDocument document = ParsedDocument.builder(metadata)
                .addElement(CodeBlockElement.builder("01234567890123456789").build())
                .build();

        RecursiveCharacterSplitter splitter = RecursiveCharacterSplitter.builder()
                .chunkSize(5)
                .chunkOverlap(0)
                .build();

        List<TextChunk> chunks = splitter.split(document);

        assertEquals(1, chunks.size());
        assertEquals(Boolean.TRUE, chunks.get(0).metadata().get("oversized"));
        assertFalse(chunks.get(0).content().isEmpty());
    }

    @Test
    void overlapLeavesRoomForNewUnicodeCodePoints() {
        var splitter = RecursiveCharacterSplitter.builder().chunkSize(3).chunkOverlap(1).build();
        var chunks = splitter.split("a😀bc💡de");
        assertEquals(List.of("a😀b", "bc💡", "💡de"), chunks.stream().map(TextChunk::content).toList());
        assertEquals(List.of(0, 3, 5), chunks.stream().map(c -> c.metadata().get("partOffset")).toList());
        assertThrows(UnsupportedOperationException.class, chunks::clear);
    }

    @Test
    void repeatedDelimitersAndOverlapsAdvanceAndFit() {
        var splitter = RecursiveCharacterSplitter.builder().chunkSize(3).chunkOverlap(2)
                .separators(List.of("。", "")).build();
        var chunks = splitter.split("A。BC。D。");
        int previousEnd = 0;
        for (var chunk : chunks) {
            int start = (int) chunk.metadata().get("partOffset");
            int end = start + chunk.content().length();
            assertTrue(start <= previousEnd && end > previousEnd);
            assertTrue(chunk.content().length() <= 3);
            previousEnd = end;
        }
        assertEquals(7, previousEnd);
        var remove = RecursiveCharacterSplitter.builder().chunkSize(3).chunkOverlap(0)
                .separators(List.of("::")).keepSeparator(false).build();
        assertEquals(List.of("AB", "CD", "EF"), remove.split("AB::CD::EF").stream().map(TextChunk::content).toList());
    }

    @Test
    void hostBudgetIsEnforcedAndAnIndivisibleUnitIsMarked() {
        var splitter = RecursiveCharacterSplitter.builder().chunkSize(3).chunkOverlap(2)
                .contentMeasure(s -> s.getBytes(java.nio.charset.StandardCharsets.UTF_8).length).build();
        var parts = splitter.split("ab😀中c");
        assertEquals(List.of("ab", "😀", "中", "c"), parts.stream().map(TextChunk::content).toList());
        assertEquals(true, parts.get(1).metadata().get("oversized"));
        assertThrows(IllegalArgumentException.class,
                () -> RecursiveCharacterSplitter.builder().contentMeasure(value -> -1).build().split("bad"));
        assertThrows(IllegalArgumentException.class, () -> RecursiveCharacterSplitter.builder()
                .separators(List.of("\uD83D")).build());
    }

    @Test
    void sourceCoordinatesAndBusinessMetadataSurviveSplitting() {
        var doc = ParsedDocument.builder(DocumentMetadata.builder().fileName("guide.md").format("md")
                        .putAttribute("version", "v2").putAttribute("page", 42).build())
                .addElement(TextElement.builder("abcdef").position(new DocumentPosition(2, 5, 17))
                        .putMetadata("author", "user").putMetadata("chunkIndex", 47).build()).build();
        var chunks = RecursiveCharacterSplitter.builder().chunkSize(3).chunkOverlap(0).build().split(doc);
        assertEquals(2, chunks.size());
        var meta = chunks.getLast().metadata();
        assertEquals("guide.md", meta.get("fileName"));
        assertEquals("v2", meta.get("version"));
        assertEquals("user", meta.get("author"));
        assertEquals(2, meta.get("page"));
        assertEquals(5, meta.get("line"));
        assertEquals(17, meta.get("charOffset"));
        assertEquals(3, meta.get("partOffset"));
        assertEquals(1, meta.get("chunkIndex"));
    }

    @Test
    void leadingSeparatorsStayWithTheNextWordWhenTheWindowHasRoom() {
        var splitter = RecursiveCharacterSplitter.builder().chunkSize(4).chunkOverlap(0).build();
        for (String source : List.of("abcd efghi", " abcdef", "abcd\n中文😀yz", "abcd  efghi", "abcd\n\nXyzz")) {
            var parts = splitter.split(source);
            assertEquals(source, String.join("", parts.stream().map(TextChunk::content).toList()));
            int offset = 0;
            for (var part : parts) {
                assertEquals(offset, part.metadata().get("partOffset"));
                offset += part.content().length();
            }
        }
        assertEquals(List.of("abcd", " efg", "hi"),
                splitter.split("abcd efghi").stream().map(TextChunk::content).toList());
    }
}
