package com.non.chain.document.html;

import com.non.chain.document.CodeBlockElement;
import com.non.chain.document.DocumentElement;
import com.non.chain.document.HeadingElement;
import com.non.chain.document.ParsedDocument;
import com.non.chain.document.DocumentSource;
import com.non.chain.document.TableElement;
import com.non.chain.document.TextElement;
import org.junit.Test;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertTrue;

public class HtmlDocumentReaderTest {

    private final HtmlDocumentReader reader = new HtmlDocumentReader();

    @Test
    public void readsNestedBlocksAndInlineTextInOrder() throws IOException {
        String html = String.join("\n",
                "<html><body>",
                "<div>Before <span>inline <em>text</em></span>",
                "<p>Nested <strong>paragraph</strong>!</p>",
                "<section>After <a href=\"#\">link</a></section>",
                "<ul><li>List <strong>item</strong></li></ul>",
                "</div>",
                "</body></html>");

        ParsedDocument document = read(html, "nested.html");

        assertEquals(4, document.elements().size());
        assertText(document.elements().get(0), "Before inline text");
        assertText(document.elements().get(1), "Nested paragraph!");
        assertText(document.elements().get(2), "After link");
        assertText(document.elements().get(3), "List item");
    }

    @Test
    public void preservesInlineWhitespaceAndBreaks() throws IOException {
        String html = String.join("\n",
                "<html><body>",
                "<p>Hello <strong>world</strong>!<br>Next &amp; final.</p>",
                "<p>tight<em>join</em></p>",
                "</body></html>");

        ParsedDocument document = read(html, "inline.html");

        assertEquals(2, document.elements().size());
        assertText(document.elements().get(0), "Hello world! Next & final.");
        assertText(document.elements().get(1), "tightjoin");
    }

    @Test
    public void preservesBlocksNestedInInlineContainers() throws IOException {
        String html = "<a href='#'><h2>Title</h2><p>A</p><p>B</p></a>";

        ParsedDocument document = read(html, "inline-blocks.html");

        assertEquals(3, document.elements().size());

        DocumentElement headingElement = document.elements().get(0);
        assertTrue(headingElement instanceof HeadingElement);
        HeadingElement heading = (HeadingElement) headingElement;
        assertEquals(2, heading.level());
        assertEquals("Title", heading.content());

        assertText(document.elements().get(1), "A");
        assertText(document.elements().get(2), "B");
    }

    @Test
    public void doesNotDuplicateNestedTableCells() throws IOException {
        String html = "<div><table><tr><td>A<table><tr><td>B</td></tr></table>C</td></tr></table></div>";

        ParsedDocument document = read(html, "nested-table.html");

        assertEquals(1, document.elements().size());

        DocumentElement tableElement = document.elements().get(0);
        assertTrue(tableElement instanceof TableElement);
        TableElement table = (TableElement) tableElement;
        assertTrue(table.headers().isEmpty());
        assertEquals(1, table.rows().size());
        assertEquals(Arrays.asList("A B C"), table.rows().get(0));
    }

    @Test
    public void preservesStructuredElementsAndIgnoresScriptsAndStyles() throws IOException {
        String html = String.join("\n",
                "<html><body>",
                "<style>.ignored { content: 'css-leak'; }</style>",
                "<script>document.write('script-leak');</script>",
                "<h2>Guide <em>title</em></h2>",
                "<table>",
                "  <thead><tr><th>Name</th><th>Value</th></tr></thead>",
                "  <tbody><tr><td>Alpha <span>1</span></td><td>Beta</td></tr></tbody>",
                "</table>",
                "<pre><code class=\"language-java\">firstLine();",
                "    secondLine();</code></pre>",
                "<p>Visible<script>leak()</script> tail</p>",
                "</body></html>");

        ParsedDocument document = read(html, "structured.html");

        assertEquals(4, document.elements().size());

        DocumentElement headingElement = document.elements().get(0);
        assertTrue(headingElement instanceof HeadingElement);
        HeadingElement heading = (HeadingElement) headingElement;
        assertEquals(2, heading.level());
        assertEquals("Guide title", heading.content());

        DocumentElement tableElement = document.elements().get(1);
        assertTrue(tableElement instanceof TableElement);
        TableElement table = (TableElement) tableElement;
        assertEquals(Arrays.asList("Name", "Value"), table.headers());
        assertEquals(1, table.rows().size());
        assertEquals(Arrays.asList("Alpha 1", "Beta"), table.rows().get(0));

        DocumentElement codeElement = document.elements().get(2);
        assertTrue(codeElement instanceof CodeBlockElement);
        CodeBlockElement code = (CodeBlockElement) codeElement;
        assertEquals("java", code.language());
        assertEquals("firstLine();\n    secondLine();", code.content());

        assertText(document.elements().get(3), "Visible tail");
    }

    private ParsedDocument read(String html, String fileName) throws IOException {
        return reader.read(DocumentSource.of(html.getBytes(StandardCharsets.UTF_8), fileName));
    }

    private void assertText(DocumentElement element, String expected) {
        assertTrue("Expected TextElement but was " + element.getClass().getSimpleName(),
                element instanceof TextElement);
        assertEquals(expected, ((TextElement) element).content());
    }
}
