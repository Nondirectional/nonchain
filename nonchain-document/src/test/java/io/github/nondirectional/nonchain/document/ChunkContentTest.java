package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ChunkContentTest {

    @Test
    void imageChunk_allowsEmptyContent() {
        TextChunk chunk = TextChunk.builder(null, ElementType.IMAGE).build();

        assertEquals("", chunk.content());
        assertEquals(ElementType.IMAGE, chunk.elementType());
        assertTrue(chunk.metadata().isEmpty());
    }

    @Test
    void textChunk_blankContent_throwsException() {
        assertThrows(IllegalArgumentException.class, () -> {
            TextChunk.builder("   ", ElementType.TEXT).build();
        });
    }
}
