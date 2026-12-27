package io.github.nondirectional.nonchain.document;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

/** Scan lines once. Record offsets before normalizing terminators or removing a UTF-8 signature. */
final class Paragraphs {
    private static final Pattern BREAK = Pattern.compile("\\R");

    private Paragraphs() {}

    static List<TextElement> read(String input, Integer page) {
        var elements = new ArrayList<TextElement>();
        int line = 1;
        int start = input.startsWith("\uFEFF") ? 1 : 0;
        var newline = BREAK.matcher(input);
        var text = new StringBuilder();
        DocumentPosition position = null;
        while (start < input.length()) {
            boolean hasNext = newline.find();
            int end = hasNext ? newline.start() : input.length();
            String part = input.substring(start, end);
            if (part.isBlank()) {
                if (position != null) {
                    elements.add(TextElement.builder(text.toString().strip()).position(position).build());
                    position = null;
                    text.setLength(0);
                }
            } else {
                if (position == null) {
                    int offset = start + part.length() - part.stripLeading().length();
                    position = new DocumentPosition(page, line, offset);
                } else {
                    text.append('\n');
                }
                text.append(part);
            }
            start = hasNext ? newline.end() : end;
            line++;
        }
        if (position != null) {
            elements.add(TextElement.builder(text.toString().strip()).position(position).build());
        }
        return elements;
    }
}
