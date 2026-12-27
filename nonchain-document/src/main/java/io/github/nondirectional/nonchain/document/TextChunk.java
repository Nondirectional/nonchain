package io.github.nondirectional.nonchain.document;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;

/** A text or atomic chunk. Images can have an empty body and are identified by their source metadata. */
public record TextChunk(String content, ElementType elementType, Map<String, Object> metadata) {
    public TextChunk {
        Objects.requireNonNull(elementType, "elementType");
        if (elementType == ElementType.IMAGE) {
            content = Objects.requireNonNullElse(content, "");
        } else if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("Missing chunk content");
        }
        metadata = Metadata.copy(metadata);
    }

    public static TextChunk text(String content) {
        return new TextChunk(content, ElementType.TEXT, Map.of());
    }

    public static Builder builder(String content, ElementType type) {
        return new Builder(content, type);
    }

    @Override
    public String toString() {
        return "TextChunk[type=" + elementType + "]";
    }

    public static final class Builder {
        private final String content;
        private final ElementType type;
        private final Map<String, Object> metadata = new LinkedHashMap<>();

        private Builder(String content, ElementType type) {
            this.content = content;
            this.type = type;
        }

        public Builder metadata(Map<String, ?> values) {
            metadata.clear();
            metadata.putAll(values);
            return this;
        }

        public Builder putMetadata(String key, Object value) {
            metadata.put(key, value);
            return this;
        }

        public TextChunk build() {
            return new TextChunk(content, type, metadata);
        }
    }
}
