package io.github.nondirectional.nonchain.model;

import java.util.Objects;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;

/** Limits are absent when the host has no reliable information about the model. */
public record ModelCapabilities(OptionalLong contextWindow, OptionalInt maxOutputTokens, Set<Feature> features) {
    public enum Feature {
        STREAMING, IMAGES, TOOLS, STRUCTURED_OUTPUT, MULTIPLE_SYSTEM_MESSAGES, PRIVATE_CONTEXT,
        /** The model sends exactly the visible input returned by its idempotent prepare method. */
        MEASURABLE_INPUT
    }

    public ModelCapabilities {
        Objects.requireNonNull(contextWindow, "contextWindow");
        Objects.requireNonNull(maxOutputTokens, "maxOutputTokens");
        features = Set.copyOf(features);
        if (contextWindow.orElse(1) <= 0 || maxOutputTokens.orElse(1) <= 0
                || maxOutputTokens.orElse(1) > contextWindow.orElse(Long.MAX_VALUE)) {
            throw new IllegalArgumentException("Invalid model limits");
        }
    }

    public static ModelCapabilities of(long window, int maxOutput, Feature... features) {
        return new ModelCapabilities(OptionalLong.of(window), OptionalInt.of(maxOutput), Set.of(features));
    }

    public static ModelCapabilities unknown(Feature... features) {
        return new ModelCapabilities(OptionalLong.empty(), OptionalInt.empty(), Set.of(features));
    }

    public boolean supports(Feature feature) {
        return features.contains(feature);
    }

    public void require(Feature feature) {
        if (!supports(feature)) {
            throw new UnsupportedCapabilityException(feature);
        }
    }

    void checkOutputLimit(Integer requested) {
        if (requested != null && (requested < 1 || requested > maxOutputTokens.orElse(Integer.MAX_VALUE)
                || requested > contextWindow.orElse(Long.MAX_VALUE))) {
            throw new IllegalArgumentException("maxOutputTokens outside model limits");
        }
    }
}
