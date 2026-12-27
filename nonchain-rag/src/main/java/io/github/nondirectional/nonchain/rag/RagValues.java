package io.github.nondirectional.nonchain.rag;

import java.util.Objects;

final class RagValues {
    private RagValues() {}

    static void requireText(String value, String field) {
        if (Objects.requireNonNull(value, field).isBlank()) {
            throw new IllegalArgumentException(field + " must not be blank");
        }
        requireUnicode(value);
    }

    // Unpaired surrogates can cause distinct source keys to collapse on a UTF-8 round trip.
    static void requireUnicode(String value) {
        if (value.codePoints().anyMatch(c -> c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)) {
            throw new IllegalArgumentException("Malformed Unicode");
        }
    }

    static void requireScalar(Object value) {
        if (value instanceof String string) {
            requireUnicode(string);
        } else if (!(value instanceof Boolean || value instanceof Integer || value instanceof Long
                || value instanceof Double number && Double.isFinite(number))) {
            throw new IllegalArgumentException("Unsupported metadata value");
        }
    }
}
