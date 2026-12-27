package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ParsedDocumentTest {

    @Test
    void fromText_blankText_returnsEmptyDocument() {
        ParsedDocument document = ParsedDocument.fromText("   \n  ");

        assertEquals("text", document.metadata().fileName());
        assertEquals("txt", document.metadata().format());
        assertTrue(document.elements().isEmpty());
    }

    @Test
    void fromText_nonBlankText_createsSingleTextElement() {
        ParsedDocument document = ParsedDocument.fromText("hello");

        assertEquals(1, document.elements().size());
        assertEquals(ElementType.TEXT, document.elements().get(0).elementType());
        assertEquals("hello", ((TextElement) document.elements().get(0)).content());
    }

    @Test
    void fromText_null_throwsException() {
        assertThrows(NullPointerException.class, () -> {
            ParsedDocument.fromText(null);
        });
    }
}
