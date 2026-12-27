package io.github.nondirectional.nonchain.document;

import java.util.LinkedHashMap;
import java.util.Map;

/** An ordered part of a document. A missing position means that the format provides no reliable coordinate. */
public sealed interface DocumentElement permits TextElement, HeadingElement, ImageElement, TableElement, CodeBlockElement {
    ElementType elementType();

    DocumentPosition position();

    Map<String, Object> metadata();

    /** Common source coordinates and attributes on all element builders. */
    abstract sealed class Builder<B extends Builder<B>> permits TextElement.Builder, HeadingElement.Builder,
            CodeBlockElement.Builder, TableElement.Builder, ImageElement.Builder {
        DocumentPosition position;
        final Map<String, Object> metadata = new LinkedHashMap<>();

        Builder() {}

        abstract B self();

        public B position(DocumentPosition position) {
            this.position = position;
            return self();
        }

        public B metadata(Map<String, ?> values) {
            metadata.clear();
            metadata.putAll(values);
            return self();
        }

        public B putMetadata(String key, Object value) {
            metadata.put(key, value);
            return self();
        }
    }
}
