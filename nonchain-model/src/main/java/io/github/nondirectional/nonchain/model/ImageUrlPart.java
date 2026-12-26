package io.github.nondirectional.nonchain.model;

import java.net.URI;
import java.util.Objects;

/** A remote image reference. No resource is fetched when creating this value. */
public record ImageUrlPart(URI url) implements ContentPart {
    public ImageUrlPart {
        Objects.requireNonNull(url, "url");
        if (url.getHost() == null || url.getUserInfo() != null
                || !("https".equalsIgnoreCase(url.getScheme()) || "http".equalsIgnoreCase(url.getScheme()))) {
            throw new IllegalArgumentException("Expected an HTTP(S) image URL without user information");
        }
    }

    @Override
    public String toString() {
        return "ImageUrlPart[redacted]";
    }
}
