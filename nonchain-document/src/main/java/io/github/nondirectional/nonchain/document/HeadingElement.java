package io.github.nondirectional.nonchain.document;

import java.util.Map;

public record HeadingElement(int level, String content, DocumentPosition position,
        Map<String, Object> metadata) implements DocumentElement {
    public HeadingElement {
        if (level < 1 || level > 6) {
            throw new IllegalArgumentException("Heading level must be between 1 and 6");
        }
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("Missing content");
        }
        metadata = Metadata.copy(metadata);
    }

    @Override
    public ElementType elementType() {
        return ElementType.HEADING;
    }

    @Override
    public String toString() {
        return "HeadingElement[position=" + position + "]";
    }

    public static Builder builder(int level, String content) {
        return new Builder(level, content);
    }

    public static final class Builder extends DocumentElement.Builder<Builder> {
        private final int level;
        private final String content;

        private Builder(int level, String content) {
            this.level = level;
            this.content = content;
        }

        @Override
        Builder self() {
            return this;
        }

        public HeadingElement build() {
            return new HeadingElement(level, content, position, metadata);
        }
    }
}
