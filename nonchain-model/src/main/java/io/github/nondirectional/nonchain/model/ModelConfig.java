package io.github.nondirectional.nonchain.model;

import java.util.Objects;

/** Shared model settings. A null generation option leaves the provider's default in effect. */
public record ModelConfig(String model, ModelCapabilities capabilities, Double temperature,
                          Integer maxOutputTokens, Double topP) {
    public ModelConfig {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Model name must not be blank");
        }
        Objects.requireNonNull(capabilities, "capabilities");
        checkSampling(temperature, topP);
        capabilities.checkOutputLimit(maxOutputTokens);
    }

    public ModelConfig(String model, ModelCapabilities capabilities) {
        this(model, capabilities, null, null, null);
    }

    static void checkSampling(Double temperature, Double topP) {
        if (temperature != null && (!Double.isFinite(temperature) || temperature < 0)) {
            throw new IllegalArgumentException("temperature must be finite and nonnegative");
        }
        if (topP != null && (!Double.isFinite(topP) || topP < 0 || topP > 1)) {
            throw new IllegalArgumentException("topP must be between 0 and 1");
        }
    }
}
