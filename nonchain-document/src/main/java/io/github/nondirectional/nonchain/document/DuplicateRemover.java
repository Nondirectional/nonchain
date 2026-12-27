package io.github.nondirectional.nonchain.document;

import java.util.HashSet;
import java.util.Locale;

/** Keep the first matching prose or heading in document order. */
public final class DuplicateRemover implements DocumentCleaner {
    private final boolean ignoreCase;
    private final boolean normalizeSpaces;

    public DuplicateRemover() {
        this(true, true);
    }

    public DuplicateRemover(boolean ignoreCase, boolean normalizeSpaces) {
        this.ignoreCase = ignoreCase;
        this.normalizeSpaces = normalizeSpaces;
    }

    @Override
    public ParsedDocument clean(ParsedDocument document) {
        var spaces = new WhitespaceNormalizer();
        var seen = new HashSet<String>();
        var result = ParsedDocument.builder(document.metadata());
        for (var element : document.elements()) {
            var key = switch (element) {
                case TextElement text -> text.content();
                case HeadingElement heading -> heading.content();
                default -> null;
            };
            if (key != null) {
                if (normalizeSpaces) {
                    key = spaces.transform(key);
                }
                if (ignoreCase) {
                    key = key.toLowerCase(Locale.ROOT);
                }
                if (!seen.add(key)) {
                    continue;
                }
            }
            result.addElement(element);
        }
        return result.build();
    }
}
