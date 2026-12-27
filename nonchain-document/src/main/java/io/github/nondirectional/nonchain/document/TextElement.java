package io.github.nondirectional.nonchain.document;

import java.util.Map;

public record TextElement(String content, DocumentPosition position,
        Map<String, Object> metadata) implements DocumentElement {
    public TextElement {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("Missing content");
        }
        metadata = Metadata.copy(metadata);
    }

    @Override
    public ElementType elementType() {
        return ElementType.TEXT;
    }

    @Override
    public String toString() {
        return "TextElement[position=" + position + "]";
    }

    public static Builder builder(String content) {
        return new Builder(content);
    }

    public static final class Builder extends DocumentElement.Builder<Builder> {
        private final String content;

        private Builder(String content) {
            this.content = content;
        }

        @Override
        Builder self() {
            return this;
        }

        public TextElement build() {
            return new TextElement(content, position, metadata);
        }
    }
}
