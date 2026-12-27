package io.github.nondirectional.nonchain.document;

import java.util.List;

/** Convenience projection for applications that index paragraphs by their position in this list. */
@FunctionalInterface
public interface TextSplitter {
    List<String> split(String text);

    static TextSplitter paragraphs() {
        return text -> Paragraphs.read(text, null).stream().map(TextElement::content).toList();
    }
}
