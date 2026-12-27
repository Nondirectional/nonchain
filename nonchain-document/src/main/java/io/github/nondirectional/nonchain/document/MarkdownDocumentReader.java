package io.github.nondirectional.nonchain.document;

import org.commonmark.node.Code;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Node;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.Text;
import org.commonmark.parser.IncludeSourceSpans;
import org.commonmark.parser.Parser;

import java.io.IOException;
import java.util.ArrayDeque;

/** CommonMark reader. Each block contributes text once, including inside lists and quotations. */
public final class MarkdownDocumentReader implements DocumentReader {
    private final Parser parser = Parser.builder().includeSourceSpans(IncludeSourceSpans.BLOCKS).build();

    @Override
    public boolean supports(String extension) {
        return "md".equalsIgnoreCase(extension) || "markdown".equalsIgnoreCase(extension);
    }

    @Override
    public ParsedDocument read(DocumentSource source) throws IOException {
        var result = ParsedDocument.builder(source.describe("markdown").build());
        var todo = new ArrayDeque<Node>();
        todo.push(parser.parse(source.utf8()));
        while (!todo.isEmpty()) {
            Node node = todo.pop();
            switch (node) {
                case Heading heading -> {
                    String title = inline(heading);
                    if (!title.isBlank()) {
                        result.addElement(HeadingElement.builder(heading.getLevel(), title).position(position(node)).build());
                    }
                }
                case Paragraph paragraph -> {
                    String text = inline(paragraph);
                    if (!text.isBlank()) {
                        result.addElement(TextElement.builder(text).position(position(node)).build());
                    }
                }
                case FencedCodeBlock code -> addCode(result, code, code.getLiteral(), code.getInfo());
                case IndentedCodeBlock code -> addCode(result, code, code.getLiteral(), null);
                default -> pushChildren(todo, node);
            }
        }
        return result.build();
    }

    private static void addCode(ParsedDocument.Builder result, Node node, String text, String language) {
        if (!text.isBlank()) {
            String content = text.endsWith("\n") ? text.substring(0, text.length() - 1) : text;
            result.addElement(CodeBlockElement.builder(content).language(language).position(position(node)).build());
        }
    }

    private static String inline(Node block) {
        var todo = new ArrayDeque<Node>();
        var result = new StringBuilder();
        pushChildren(todo, block);
        while (!todo.isEmpty()) {
            var child = todo.pop();
            switch (child) {
                case Text text -> result.append(text.getLiteral());
                case Code code -> result.append(code.getLiteral());
                case SoftLineBreak ignored -> result.append(' ');
                case HardLineBreak ignored -> result.append('\n');
                default -> pushChildren(todo, child);
            }
        }
        return result.toString().strip();
    }

    private static void pushChildren(ArrayDeque<Node> todo, Node parent) {
        for (Node node = parent.getLastChild(); node != null; node = node.getPrevious()) {
            todo.push(node);
        }
    }

    private static DocumentPosition position(Node node) {
        if (node.getSourceSpans().isEmpty()) {
            return null;
        }
        var first = node.getSourceSpans().getFirst();
        return new DocumentPosition(null, first.getLineIndex() + 1, first.getInputIndex());
    }
}
