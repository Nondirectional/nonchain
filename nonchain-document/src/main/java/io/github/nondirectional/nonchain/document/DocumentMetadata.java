package io.github.nondirectional.nonchain.document;

import java.util.LinkedHashMap;
import java.util.Map;

/** Source-level information preserved by cleaning and splitting. */
public record DocumentMetadata(String fileName, String format, Integer pageCount, Map<String, Object> attributes) {
    public DocumentMetadata {
        if (pageCount != null && pageCount < 0) {
            throw new IllegalArgumentException("Page count cannot be negative");
        }
        attributes = Metadata.copy(attributes);
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public String toString() {
        return "DocumentMetadata[pageCount=" + pageCount + "]";
    }

    public static final class Builder {
        private String fileName;
        private String format;
        private Integer pageCount;
        private final Map<String, Object> attributes = new LinkedHashMap<>();

        private Builder() {}

        public Builder fileName(String name) {
            fileName = name;
            return this;
        }

        public Builder format(String format) {
            this.format = format;
            return this;
        }

        public Builder pageCount(Integer count) {
            pageCount = count;
            return this;
        }

        public Builder attributes(Map<String, ?> values) {
            attributes.clear();
            attributes.putAll(values);
            return this;
        }

        public Builder putAttribute(String key, Object value) {
            attributes.put(key, value);
            return this;
        }

        public DocumentMetadata build() {
            return new DocumentMetadata(fileName, format, pageCount, attributes);
        }
    }
}
