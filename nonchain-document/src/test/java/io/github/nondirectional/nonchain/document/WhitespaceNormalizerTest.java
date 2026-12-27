package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class WhitespaceNormalizerTest {

    private final WhitespaceNormalizer normalizer = new WhitespaceNormalizer();
    private final DocumentMetadata metadata = DocumentMetadata.builder()
            .fileName("test.txt")
            .format("txt")
            .build();

    @Test
    void multipleSpaces_collapsed() {
        ParsedDocument doc = docWithText("hello    world");
        ParsedDocument result = normalizer.clean(doc);

        assertEquals("hello world", textContent(result));
    }

    @Test
    void leadingTrailingWhitespace_trimmed() {
        ParsedDocument doc = docWithText("   hello world   ");
        ParsedDocument result = normalizer.clean(doc);

        assertEquals("hello world", textContent(result));
    }

    @Test
    void tabsAndNewlines_normalized() {
        ParsedDocument doc = docWithText("hello\t\n\tworld");
        ParsedDocument result = normalizer.clean(doc);

        assertEquals("hello world", textContent(result));
    }

    @Test
    void noWhitespace_unchanged() {
        ParsedDocument doc = docWithText("hello");
        ParsedDocument result = normalizer.clean(doc);

        assertEquals("hello", textContent(result));
    }

    @Test
    void blankAfterNormalization_removed() {
        assertTrue(normalizer.clean(docWithText("\u00a0")).elements().isEmpty());
        ParsedDocument doc = ParsedDocument.builder(metadata)
                .addElement(TextElement.builder("keep this").build())
                .addElement(HeadingElement.builder(2, "\u00a0").build())
                .addElement(TextElement.builder("also keep").build())
                .build();
        ParsedDocument result = normalizer.clean(doc);

        assertEquals(2, result.elements().size());
    }

    @Test
    void headingContent_normalized() {
        ParsedDocument doc = ParsedDocument.builder(metadata)
                .addElement(HeadingElement.builder(1, "  title   with   spaces  ").build())
                .build();
        ParsedDocument result = normalizer.clean(doc);

        assertEquals("title with spaces", headingContent(result));
        assertEquals(1, ((HeadingElement) result.elements().get(0)).level());
    }

    @Test
    void imageElement_passedThrough() {
        ParsedDocument doc = ParsedDocument.builder(metadata)
                .addElement(TextElement.builder("hello  world").build())
                .addElement(ImageElement.builder(new byte[]{1, 2, 3}, "image/png").fileName("test.png").build())
                .build();
        ParsedDocument result = normalizer.clean(doc);

        assertEquals(2, result.elements().size());
        assertEquals(ElementType.IMAGE, result.elements().get(1).elementType());
    }

    @Test
    void positionAndMetadata_preserved() {
        DocumentPosition pos = DocumentPosition.builder().lineNumber(5).build();
        ParsedDocument doc = ParsedDocument.builder(metadata)
                .addElement(TextElement.builder("hello  world")
                        .position(pos)
                        .build())
                .build();
        ParsedDocument result = normalizer.clean(doc);

        TextElement element = (TextElement) result.elements().get(0);
        assertEquals(Integer.valueOf(5), element.position().lineNumber());
    }

    private ParsedDocument docWithText(String text) {
        return ParsedDocument.builder(metadata)
                .addElement(TextElement.builder(text).build())
                .build();
    }

    private String textContent(ParsedDocument doc) {
        return ((TextElement) doc.elements().get(0)).content();
    }

    private String headingContent(ParsedDocument doc) {
        return ((HeadingElement) doc.elements().get(0)).content();
    }
}
