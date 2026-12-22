package com.non.chain.document.html;

import com.non.chain.document.CodeBlockElement;
import com.non.chain.document.DocumentElement;
import com.non.chain.document.DocumentMetadata;
import com.non.chain.document.DocumentPosition;
import com.non.chain.document.DocumentReader;
import com.non.chain.document.DocumentSource;
import com.non.chain.document.HeadingElement;
import com.non.chain.document.ParsedDocument;
import com.non.chain.document.TableElement;
import com.non.chain.document.TextElement;

import org.jsoup.Jsoup;
import org.jsoup.nodes.Document;
import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.select.Elements;

import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.regex.Pattern;

public class HtmlDocumentReader implements DocumentReader {

    private static final Set<String> SUPPORTED_EXTENSIONS = Set.of("html", "htm");

    private static final Set<String> HEADING_TAGS = Set.of("h1", "h2", "h3", "h4", "h5", "h6");

    private static final Set<String> IGNORED_TAGS = Set.of("script", "style");

    private static final Pattern HTML_WHITESPACE = Pattern.compile("[ \\t\\n\\r\\f]+");

    @Override
    public boolean supports(String extension) {
        return extension != null && SUPPORTED_EXTENSIONS.contains(extension.toLowerCase());
    }

    @Override
    public ParsedDocument read(DocumentSource source) throws IOException {
        Document doc;
        try (InputStream is = source.inputStream()) {
            doc = Jsoup.parse(is, "UTF-8", "");
        }

        List<DocumentElement> elements = new ArrayList<>();
        Element body = doc.body();
        if (body != null) {
            StringBuilder pendingText = new StringBuilder();
            processChildren(body, elements, pendingText, 1);
            flushText(pendingText, elements, 1);
        }

        DocumentMetadata metadata = DocumentMetadata.builder()
                .fileName(source.fileName())
                .format("html")
                .build();

        return ParsedDocument.builder(metadata)
                .elements(elements)
                .build();
    }

    private void processChildren(Element parent, List<DocumentElement> elements,
                                 StringBuilder pendingText, int lineNumber) {
        for (Node child : parent.childNodes()) {
            if (child instanceof TextNode) {
                pendingText.append(((TextNode) child).getWholeText());
                continue;
            }
            if (!(child instanceof Element)) {
                continue;
            }

            Element element = (Element) child;
            String tagName = element.normalName();

            if (IGNORED_TAGS.contains(tagName)) {
                continue;
            }
            if ("br".equals(tagName)) {
                pendingText.append(' ');
                continue;
            }
            if (!element.isBlock()) {
                processChildren(element, elements, pendingText, lineNumber);
                continue;
            }

            flushText(pendingText, elements, lineNumber);

            if (HEADING_TAGS.contains(tagName)) {
                String text = element.text().trim();
                if (!text.isEmpty()) {
                    int level = Integer.parseInt(tagName.substring(1));
                    elements.add(HeadingElement.builder(level, text)
                            .position(DocumentPosition.builder()
                                    .lineNumber(lineNumber)
                                    .build())
                            .build());
                }
            } else if ("table".equals(tagName)) {
                TableElement table = parseTable(element, lineNumber);
                if (table != null) {
                    elements.add(table);
                }
            } else if ("pre".equals(tagName)) {
                Element codeEl = element.selectFirst("code");
                String content = codeEl != null ? codeEl.wholeText() : element.wholeText();
                if (content != null && !content.trim().isEmpty()) {
                    String language = null;
                    if (codeEl != null) {
                        for (String cls : codeEl.classNames()) {
                            if (cls.startsWith("language-")) {
                                language = cls.substring(9);
                                break;
                            }
                        }
                    }
                    elements.add(CodeBlockElement.builder(content.trim())
                            .language(language)
                            .position(DocumentPosition.builder()
                                    .lineNumber(lineNumber)
                                    .build())
                            .build());
                }
            } else {
                processChildren(element, elements, pendingText, lineNumber);
            }

            flushText(pendingText, elements, lineNumber);
        }
    }

    private void flushText(StringBuilder pendingText, List<DocumentElement> elements, int lineNumber) {
        String text = HTML_WHITESPACE.matcher(pendingText).replaceAll(" ").trim();
        pendingText.setLength(0);
        if (!text.isEmpty()) {
            elements.add(TextElement.builder(text)
                    .position(DocumentPosition.builder()
                            .lineNumber(lineNumber)
                            .build())
                    .build());
        }
    }

    private TableElement parseTable(Element tableEl, int lineNumber) {
        Elements rows = tableEl.select("> tr, > thead > tr, > tbody > tr, > tfoot > tr");
        if (rows.isEmpty()) {
            return null;
        }

        TableElement.Builder builder = TableElement.builder()
                .position(DocumentPosition.builder()
                        .lineNumber(lineNumber)
                        .build());

        boolean firstRow = true;
        for (Element row : rows) {
            Elements cells = row.select("> th, > td");
            List<String> cellTexts = new ArrayList<>();
            boolean hasHeaderCell = false;
            for (Element cell : cells) {
                cellTexts.add(cell.text().trim());
                if ("th".equals(cell.normalName())) {
                    hasHeaderCell = true;
                }
            }

            if (firstRow && hasHeaderCell) {
                builder.headers(cellTexts);
                firstRow = false;
            } else {
                if (!cellTexts.isEmpty()) {
                    builder.addRow(cellTexts);
                }
                firstRow = false;
            }
        }

        return builder.build();
    }
}
