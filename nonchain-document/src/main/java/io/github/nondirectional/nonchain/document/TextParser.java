package io.github.nondirectional.nonchain.document;

import java.nio.charset.CharacterCodingException;
import java.util.Locale;

/** Strict UTF-8 decoder. Paragraph positions refer to the original decoded input. */
public final class TextParser implements DocumentReader {
    private static final TextParser UTF8 = new TextParser();

    private TextParser() {}

    public static TextParser utf8() {
        return UTF8;
    }

    public ParsedDocument parse(byte[] bytes) throws CharacterCodingException {
        return read(DocumentSource.of(bytes, "text.txt"));
    }

    @Override
    public boolean supports(String extension) {
        if (extension == null) {
            return false;
        }
        return switch (extension.toLowerCase(Locale.ROOT)) {
            case "txt", "text" -> true;
            default -> false;
        };
    }

    @Override
    public ParsedDocument read(DocumentSource source) throws CharacterCodingException {
        return ParsedDocument.builder(source.describe("txt").build())
                .elements(Paragraphs.read(source.utf8(), null)).build();
    }
}
