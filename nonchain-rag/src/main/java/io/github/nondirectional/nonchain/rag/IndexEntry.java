package io.github.nondirectional.nonchain.rag;

import java.util.Map;

/**
 * Text and optional source attributes. Supported values are strings, booleans, integers,
 * longs and finite doubles. These attributes cannot grant access or change a citation.
 */
public record IndexEntry(String text, Map<String, Object> metadata) {
    public IndexEntry {
        RagValues.requireText(text, "text");
        metadata = Map.copyOf(metadata);
        for (var field : metadata.entrySet()) {
            RagValues.requireText(field.getKey(), "metadata key");
            var value = field.getValue();
            if (value instanceof String string) {
                RagValues.requireUnicode(string);
            } else if (!(value instanceof Boolean || value instanceof Integer || value instanceof Long
                    || value instanceof Double number && Double.isFinite(number))) {
                throw new IllegalArgumentException("Unsupported metadata value");
            }
        }
    }

    public IndexEntry(String text) {
        this(text, Map.of());
    }

    @Override
    public String toString() {
        return "IndexEntry[redacted]";
    }
}
