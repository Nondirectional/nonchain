package io.github.nondirectional.nonchain.document;

/** Page and line start at one. Offsets use UTF-16 code units from zero. Unknown coordinates are null. */
public record DocumentPosition(Integer pageNumber, Integer lineNumber, Integer charOffset) {
    public DocumentPosition {
        if (pageNumber != null && pageNumber < 1 || lineNumber != null && lineNumber < 1
                || charOffset != null && charOffset < 0) {
            throw new IllegalArgumentException("Invalid document position");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder {
        private Integer page;
        private Integer line;
        private Integer offset;

        private Builder() {}

        public Builder pageNumber(Integer page) {
            this.page = page;
            return this;
        }

        public Builder lineNumber(Integer line) {
            this.line = line;
            return this;
        }

        public Builder charOffset(Integer offset) {
            this.offset = offset;
            return this;
        }

        public DocumentPosition build() {
            return new DocumentPosition(page, line, offset);
        }
    }
}
