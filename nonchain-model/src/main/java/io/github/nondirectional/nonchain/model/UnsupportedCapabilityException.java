package io.github.nondirectional.nonchain.model;

import java.io.Serial;

/** Raised before dispatch when a request requires an unavailable model feature. */
public final class UnsupportedCapabilityException extends IllegalArgumentException {
    @Serial
    private static final long serialVersionUID = 1L;

    private final ModelCapabilities.Feature feature;

    public UnsupportedCapabilityException(ModelCapabilities.Feature feature) {
        super("Unsupported model capability: " + feature);
        this.feature = feature;
    }

    public ModelCapabilities.Feature feature() {
        return feature;
    }
}
