package io.github.nondirectional.nonchain.document;

import java.util.Map;

public record CodeBlockElement(String content, String language, DocumentPosition position,
        Map<String, Object> metadata) implements DocumentElement {
    public CodeBlockElement {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("Missing content");
        }
        metadata = Metadata.copy(metadata);
    }

    @Override
    public ElementType elementType() {
        return ElementType.CODE_BLOCK;
    }

    @Override
    public String toString() {
        return "CodeBlockElement[position=" + position + "]";
    }

    public static Builder builder(String content) {
        return new Builder(content);
    }

    public static final class Builder extends DocumentElement.Builder<Builder> {
        private final String content;
        private String language;

        private Builder(String content) {
            this.content = content;
        }

        @Override
        Builder self() {
            return this;
        }

        public Builder language(String value) {
            language = value;
            return this;
        }

        public CodeBlockElement build() {
            return new CodeBlockElement(content, language, position, metadata);
        }
    }
}
