package io.github.nondirectional.nonchain.document;

import java.util.ArrayList;
import java.util.Objects;

/** Merge short text with preceding text on the same page when their metadata agrees. */
public final class ShortFragmentMerger implements DocumentCleaner {
    private final int threshold;

    public ShortFragmentMerger() {
        this(50);
    }

    public ShortFragmentMerger(int threshold) {
        if (threshold < 1) {
            throw new IllegalArgumentException("Threshold must be positive");
        }
        this.threshold = threshold;
    }

    @Override
    public ParsedDocument clean(ParsedDocument document) {
        var elements = new ArrayList<DocumentElement>();
        var source = document.elements();
        for (int i = 0; i < source.size(); i++) {
            if (!(source.get(i) instanceof TextElement first)) {
                elements.add(source.get(i));
                continue;
            }
            var text = new StringBuilder(first.content());
            while (i + 1 < source.size() && source.get(i + 1) instanceof TextElement part
                    && part.content().codePointCount(0, part.content().length()) < threshold
                    && first.metadata().equals(part.metadata()) && Objects.equals(page(first), page(part))) {
                text.append(' ').append(part.content());
                i++;
            }
            elements.add(text.length() == first.content().length()
                    ? first : new TextElement(text.toString(), first.position(), first.metadata()));
        }
        return new ParsedDocument(document.metadata(), elements);
    }

    private static Integer page(TextElement element) {
        return element.position() == null ? null : element.position().pageNumber();
    }
}
