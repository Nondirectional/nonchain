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
            RagValues.requireScalar(field.getValue());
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
