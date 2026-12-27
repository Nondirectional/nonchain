package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;

import static org.junit.jupiter.api.Assertions.*;

class MarkdownDocumentReaderTest {

    private final MarkdownDocumentReader reader = new MarkdownDocumentReader();

    @Test
    void readsNestedListsAndQuotesInOrderWithoutDuplicates() throws IOException {
        String markdown = String.join("\n",
                "# Guide",
                "",
                "Intro with **bold**, *italic*, and `inline code`.",
                "",
                "> Quoted first",
                ">",
                "> - Item one",
                ">   - Nested item",
                ">",
                "> > Inner quote",
                ">",
                "> Last quote",
                "",
                "After quote.",
                "",
                "1. Ordered first",
                "   - Bullet inside",
                "2. Ordered second");

        ParsedDocument document = read(markdown, "nested.md");

        assertEquals(11, document.elements().size());

        DocumentElement headingElement = document.elements().get(0);
        assertTrue(headingElement instanceof HeadingElement);
        HeadingElement heading = (HeadingElement) headingElement;
        assertEquals(1, heading.level());
        assertEquals("Guide", heading.content());

        assertText(document.elements().get(1), "Intro with bold, italic, and inline code.");
        assertText(document.elements().get(2), "Quoted first");
        assertText(document.elements().get(3), "Item one");
        assertText(document.elements().get(4), "Nested item");
        assertText(document.elements().get(5), "Inner quote");
        assertText(document.elements().get(6), "Last quote");
        assertText(document.elements().get(7), "After quote.");
        assertText(document.elements().get(8), "Ordered first");
        assertText(document.elements().get(9), "Bullet inside");
        assertText(document.elements().get(10), "Ordered second");
    }

    @Test
    void preservesHeadingsAndCodeBlocksNestedInContainers() throws IOException {
        String markdown = String.join("\n",
                "## Setup",
                "",
                "> ```java",
                "> int value = 1;",
                "> ```",
                "",
                "- Item text",
                "",
                "  ### Details",
                "",
                "  ```bash",
                "  echo hi",
                "  ```");

        ParsedDocument document = read(markdown, "structured.md");

        assertEquals(5, document.elements().size());

        DocumentElement firstHeadingElement = document.elements().get(0);
        assertTrue(firstHeadingElement instanceof HeadingElement);
        HeadingElement firstHeading = (HeadingElement) firstHeadingElement;
        assertEquals(2, firstHeading.level());
        assertEquals("Setup", firstHeading.content());

        DocumentElement firstCodeElement = document.elements().get(1);
        assertTrue(firstCodeElement instanceof CodeBlockElement);
        CodeBlockElement firstCode = (CodeBlockElement) firstCodeElement;
        assertEquals("java", firstCode.language());
        assertEquals("int value = 1;", firstCode.content());

        assertText(document.elements().get(2), "Item text");

        DocumentElement secondHeadingElement = document.elements().get(3);
        assertTrue(secondHeadingElement instanceof HeadingElement);
        HeadingElement secondHeading = (HeadingElement) secondHeadingElement;
        assertEquals(3, secondHeading.level());
        assertEquals("Details", secondHeading.content());

        DocumentElement secondCodeElement = document.elements().get(4);
        assertTrue(secondCodeElement instanceof CodeBlockElement);
        CodeBlockElement secondCode = (CodeBlockElement) secondCodeElement;
        assertEquals("bash", secondCode.language());
        assertEquals("echo hi", secondCode.content());
    }

    @Test
    void preservesInlineWhitespaceAndLineBreaks() throws IOException {
        String markdown = String.join("\n",
                "First line  ",
                "second line with soft",
                "wrap and **bold**.");

        ParsedDocument document = read(markdown, "inline.md");

        assertEquals(1, document.elements().size());
        assertText(document.elements().get(0),
                "First line\nsecond line with soft wrap and bold.");
    }

    private ParsedDocument read(String markdown, String fileName) throws IOException {
        return reader.read(DocumentSource.of(markdown.getBytes(StandardCharsets.UTF_8), fileName));
    }

    private void assertText(DocumentElement element, String expected) {
        assertInstanceOf(TextElement.class, element);
        assertEquals(expected, ((TextElement) element).content());
    }

    @Test
    void nestedBlocksHaveTheirOwnSourcePositions() throws Exception {
        var doc = read("# Top\n\n- first\n- second\n\n> quote\n\n    code\n", "chapter.md");
        assertEquals(java.util.List.of(1, 3, 4, 6, 8), doc.elements().stream()
                .map(e -> e.position().lineNumber()).toList());
        assertEquals("Top\n\nfirst\n\nsecond\n\nquote\n\ncode", doc.cleanText());
        assertInstanceOf(CodeBlockElement.class, doc.elements().getLast());
    }
}
