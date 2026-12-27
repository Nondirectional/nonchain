package io.github.nondirectional.nonchain.document;

import java.text.Normalizer;

/** Convert full-width ASCII and ideographic spaces, then compose canonical equivalents. */
public final class UnicodeNormalizer extends TextContentCleaner {
    @Override
    String transform(String text) {
        var converted = new StringBuilder(text.length());
        text.codePoints().forEach(c -> converted.appendCodePoint(
                c == 0x3000 ? ' ' : c >= 0xff01 && c <= 0xff5e ? c - 0xfee0 : c));
        return Normalizer.normalize(converted, Normalizer.Form.NFC);
    }
}
