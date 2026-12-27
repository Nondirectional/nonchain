package io.github.nondirectional.nonchain.document;

/** Strip control, format, private-use and unpaired surrogate characters. Preserve tabs and line endings. */
public final class ControlCharacterRemover extends TextContentCleaner {
    @Override
    String transform(String text) {
        var clean = new StringBuilder(text.length());
        text.codePoints().filter(ControlCharacterRemover::keep).forEach(clean::appendCodePoint);
        return clean.toString();
    }

    private static boolean keep(int c) {
        if (c == '\n' || c == '\r' || c == '\t') {
            return true;
        }
        return switch (Character.getType(c)) {
            case Character.CONTROL, Character.FORMAT, Character.PRIVATE_USE, Character.SURROGATE -> false;
            default -> true;
        };
    }
}
