package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;

import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class TextParserTest {
    @Test
    void handbookParagraphsMatchTheIndexInput() throws Exception {
        var bytes = "访客须在前台登记\n\n办公时间为九点至十七点。\n".getBytes(StandardCharsets.UTF_8);
        var document = TextParser.utf8().parse(bytes);
        assertEquals(List.of("访客须在前台登记", "办公时间为九点至十七点。"),
                TextSplitter.paragraphs().split(document.cleanText()));
        assertEquals(List.of(), TextSplitter.paragraphs().split(" \n\r\n  "));
        assertTrue(TextParser.utf8().parse(new byte[0]).elements().isEmpty());
        assertThrows(CharacterCodingException.class, () -> TextParser.utf8().parse(new byte[]{(byte) 0xff}));
    }

    @Test
    void exactInputOffsetsSurviveBomCrLfAndRepeatedBlankLines() throws Exception {
        String input = "\uFEFF  \r\n \t开篇 \r\n多行😀\r\n \t\r\n\r\n 末尾\n\n";
        var parsed = TextParser.utf8().parse(input.getBytes(StandardCharsets.UTF_8));
        assertEquals(2, parsed.elements().size());
        var first = (TextElement) parsed.elements().getFirst();
        var last = (TextElement) parsed.elements().getLast();
        assertEquals("开篇 \n多行😀", first.content());
        assertEquals(2, first.position().lineNumber());
        assertEquals(input.indexOf("开篇"), first.position().charOffset());
        assertEquals(6, last.position().lineNumber());
        assertEquals(input.indexOf("末尾"), last.position().charOffset());
        assertEquals("末尾", last.content());
        assertEquals(1, TextParser.utf8().parse("\uFEFFa".getBytes(StandardCharsets.UTF_8))
                .elements().getFirst().position().charOffset());
    }

    @Test
    void reusableInputAndNestedMetadataDoNotRetainMutableAliases() throws Exception {
        byte[] data = "source".getBytes(StandardCharsets.UTF_8);
        var labels = new ArrayList<>(List.of("v1"));
        var meta = new HashMap<String, Object>();
        meta.put("versions", labels);
        var source = DocumentSource.of(data, "GUIDE.TXT", meta);
        var element = TextElement.builder("first").metadata(meta).build();
        var chunk = TextChunk.builder("first", ElementType.TEXT).metadata(meta).build();
        labels.clear();
        meta.clear();
        data[0] = 'X';
        source.bytes()[1] = 'Y';
        var readers = DocumentReaders.of(TextParser.utf8());
        for (int i = 0; i < 2; i++) {
            var doc = readers.read(source);
            assertEquals("GUIDE.TXT", doc.metadata().fileName());
            assertEquals("source", doc.cleanText());
            assertEquals(Map.of("versions", List.of("v1")), doc.metadata().attributes());
            assertEquals(doc.metadata().attributes(), element.metadata());
            assertEquals(doc.metadata().attributes(), chunk.metadata());
            assertThrows(UnsupportedOperationException.class, () -> doc.elements().clear());
            assertThrows(UnsupportedOperationException.class, () -> ((List<?>) chunk.metadata().get("versions")).clear());
        }
        assertThrows(IllegalArgumentException.class, () -> readers.read(DocumentSource.of(data, "book.unknown")));
        meta.put("self", meta);
        assertThrows(IllegalArgumentException.class, () -> DocumentSource.of(data, "bad.txt", meta));
        assertThrows(IllegalArgumentException.class, () -> TextChunk.builder("x", ElementType.TEXT)
                .putMetadata("object", new StringBuilder()).build());
    }

    @Test
    void imageAndTableCopiesAreIndependent() {
        var bytes = new byte[]{1, 2, 3};
        var image = ImageElement.builder(bytes, "image/jpeg").build();
        bytes[1] = 7;
        image.data()[0] = 8;
        assertArrayEquals(new byte[]{1, 2, 3}, image.data());
        var row = new ArrayList<>(List.of("one"));
        var table = TableElement.builder().addHeader("label").addRow(row).build();
        row.clear();
        assertEquals(List.of(List.of("one")), table.rows());
        assertThrows(UnsupportedOperationException.class, () -> table.rows().getFirst().clear());
        assertThrows(IllegalArgumentException.class, () -> DocumentPosition.builder().lineNumber(0).build());
        assertThrows(IllegalArgumentException.class, () -> DocumentPosition.builder().charOffset(-1).build());
    }

    @Test
    void reusingContainersCannotBypassMetadataDepthLimit() {
        var nested = new java.util.LinkedHashMap<String, Object>();
        Object previous = "value";
        for (int i = 1; i <= 32; i++) {
            previous = List.of(previous);
            nested.put("item" + i, previous);
        }
        assertThrows(IllegalArgumentException.class, () -> new DocumentMetadata("x", "txt", null, nested));
    }
}
