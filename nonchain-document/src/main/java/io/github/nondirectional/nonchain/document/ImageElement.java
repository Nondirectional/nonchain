package io.github.nondirectional.nonchain.document;

import java.util.Map;

/** Encoded image data. Both the builder and accessor isolate the byte array. */
public final class ImageElement implements DocumentElement {
    private final byte[] data;
    private final String mimeType;
    private final String fileName;
    private final Integer width;
    private final Integer height;
    private final DocumentPosition position;
    private final Map<String, Object> metadata;

    private ImageElement(Builder builder) {
        data = builder.data;
        mimeType = builder.mimeType;
        fileName = builder.fileName;
        width = builder.width;
        height = builder.height;
        position = builder.position;
        metadata = Metadata.copy(builder.metadata);
        if (data.length == 0 || mimeType.isBlank()) {
            throw new IllegalArgumentException("Missing encoded image or MIME type");
        }
        if (width != null && width < 1 || height != null && height < 1) {
            throw new IllegalArgumentException("Invalid image dimensions");
        }
    }

    public byte[] data() {
        return data.clone();
    }

    public String mimeType() {
        return mimeType;
    }

    public String fileName() {
        return fileName;
    }

    public Integer width() {
        return width;
    }

    public Integer height() {
        return height;
    }

    @Override
    public ElementType elementType() {
        return ElementType.IMAGE;
    }

    @Override
    public DocumentPosition position() {
        return position;
    }

    @Override
    public Map<String, Object> metadata() {
        return metadata;
    }

    public static Builder builder(byte[] data, String mimeType) {
        return new Builder(data, mimeType);
    }

    public static final class Builder extends DocumentElement.Builder<Builder> {
        private final byte[] data;
        private final String mimeType;
        private String fileName;
        private Integer width;
        private Integer height;

        private Builder(byte[] data, String mimeType) {
            this.data = data.clone();
            this.mimeType = mimeType;
        }

        @Override
        Builder self() {
            return this;
        }

        public Builder fileName(String value) {
            fileName = value;
            return this;
        }

        public Builder width(Integer value) {
            width = value;
            return this;
        }

        public Builder height(Integer value) {
            height = value;
            return this;
        }

        public ImageElement build() {
            return new ImageElement(this);
        }
    }
}
