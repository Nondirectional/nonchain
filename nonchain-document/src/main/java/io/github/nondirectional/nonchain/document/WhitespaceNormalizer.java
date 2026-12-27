package io.github.nondirectional.nonchain.document;

import java.util.regex.Pattern;

/** Collapse runs of Unicode whitespace into a single space in each element. */
public final class WhitespaceNormalizer extends TextContentCleaner {
    private static final Pattern SPACES = Pattern.compile("(?U)\\s+");

    @Override
    String transform(String text) {
        return SPACES.matcher(text).replaceAll(" ").strip();
    }
}
