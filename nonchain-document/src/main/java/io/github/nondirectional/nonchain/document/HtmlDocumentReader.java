package io.github.nondirectional.nonchain.document;

import org.jsoup.nodes.Element;
import org.jsoup.nodes.Node;
import org.jsoup.nodes.TextNode;
import org.jsoup.parser.Parser;
import org.jsoup.select.NodeFilter;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Reads visible body text and structural blocks with jsoup. No external resources are loaded. */
public final class HtmlDocumentReader implements DocumentReader {
    @Override
    public boolean supports(String extension) {
        return "html".equalsIgnoreCase(extension) || "htm".equalsIgnoreCase(extension);
    }

    @Override
    public ParsedDocument read(DocumentSource source) throws IOException {
        var document = Parser.htmlParser().setTrackPosition(true).parseInput(source.utf8(), "");
        var result = ParsedDocument.builder(source.describe("html").build());
        document.select("script,style").remove();
        var collector = new Collector(result);
        document.body().filter(collector);
        collector.flush();
        return result.build();
    }

    private static final class Collector implements NodeFilter {
        private static final Pattern SPACES = Pattern.compile("[ \\t\\n\\r\\f]+");
        private final ParsedDocument.Builder result;
        private final StringBuilder text = new StringBuilder();
        private DocumentPosition start;

        Collector(ParsedDocument.Builder result) {
            this.result = result;
        }

        @Override
        public FilterResult head(Node node, int depth) {
            if (node instanceof TextNode part) {
                if (start == null && !part.isBlank()) {
                    start = position(part);
                }
                text.append(part.getWholeText());
            } else if (node instanceof Element element) {
                switch (element.normalName()) {
                    case "br" -> text.append(' ');
                    case "h1", "h2", "h3", "h4", "h5", "h6" -> {
                        flush();
                        String heading = element.text().strip();
                        if (!heading.isBlank()) {
                            int level = element.normalName().charAt(1) - '0';
                            result.addElement(HeadingElement.builder(level, heading).position(position(element)).build());
                        }
                        return FilterResult.SKIP_CHILDREN;
                    }
                    case "table" -> {
                        flush();
                        table(element);
                        return FilterResult.SKIP_CHILDREN;
                    }
                    case "pre" -> {
                        flush();
                        code(element);
                        return FilterResult.SKIP_CHILDREN;
                    }
                    default -> {
                        if (element.isBlock()) {
                            flush();
                            start = position(element);
                        }
                    }
                }
            }
            return FilterResult.CONTINUE;
        }

        @Override
        public FilterResult tail(Node node, int depth) {
            if (node instanceof Element element && element.isBlock()) {
                flush();
            }
            return FilterResult.CONTINUE;
        }

        private void flush() {
            String content = SPACES.matcher(text).replaceAll(" ").strip();
            if (!content.isBlank()) {
                result.addElement(TextElement.builder(content).position(start).build());
            }
            text.setLength(0);
            start = null;
        }

        private void table(Element table) {
            List<String> headers = List.of();
            var rows = new ArrayList<List<String>>();
            for (var row : table.select("> tr, > thead > tr, > tbody > tr, > tfoot > tr")) {
                var cells = row.select("> th, > td");
                var values = cells.stream().map(Element::text).toList();
                if (headers.isEmpty() && rows.isEmpty() && cells.stream().anyMatch(c -> c.normalName().equals("th"))) {
                    headers = values;
                } else if (!values.isEmpty()) {
                    rows.add(values);
                }
            }
            if (!headers.isEmpty() || !rows.isEmpty()) {
                result.addElement(TableElement.builder().headers(headers).rows(rows).position(position(table)).build());
            }
        }

        private void code(Element pre) {
            String content = pre.wholeText();
            if (!content.isBlank()) {
                var code = pre.selectFirst("code");
                String language = (code == null ? pre : code).classNames().stream()
                        .filter(c -> c.startsWith("language-")).map(c -> c.substring(9)).findFirst().orElse(null);
                result.addElement(CodeBlockElement.builder(content).language(language).position(position(pre)).build());
            }
        }

        private static DocumentPosition position(Node node) {
            var range = node.sourceRange();
            if (!range.isTracked() || range.isImplicit()) {
                return null;
            }
            var point = range.start();
            return new DocumentPosition(null, point.lineNumber(), point.pos());
        }
    }
}
