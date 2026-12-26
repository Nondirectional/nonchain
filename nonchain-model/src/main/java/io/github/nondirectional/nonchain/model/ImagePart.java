package io.github.nondirectional.nonchain.model;

import java.util.Arrays;
import java.util.Locale;
import java.util.Objects;

/** Inline image bytes, copied on both input and output. */
public record ImagePart(String mediaType, byte[] bytes) implements ContentPart {
    public ImagePart {
        mediaType = Objects.requireNonNull(mediaType, "mediaType").toLowerCase(Locale.ROOT);
        if (!mediaType.matches("image/[a-z0-9][a-z0-9.+-]*") || bytes.length == 0) {
            throw new IllegalArgumentException("Expected a nonempty image and its media type");
        }
        bytes = bytes.clone();
    }

    public static ImagePart of(String mediaType, byte[] bytes) {
        return new ImagePart(mediaType, bytes);
    }

    @Override
    public byte[] bytes() {
        return bytes.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof ImagePart image && mediaType.equals(image.mediaType)
                && Arrays.equals(bytes, image.bytes);
    }

    @Override
    public int hashCode() {
        return 31 * mediaType.hashCode() + Arrays.hashCode(bytes);
    }

    @Override
    public String toString() {
        return "ImagePart[mediaType=" + mediaType + ", size=" + bytes.length + "]";
    }
}
