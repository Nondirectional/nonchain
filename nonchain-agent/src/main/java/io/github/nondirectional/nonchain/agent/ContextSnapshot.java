package io.github.nondirectional.nonchain.agent;

import java.util.List;
import java.util.Objects;

/** Trusted platform policy and untrusted reference data for one run. Most relevant references come first. */
public record ContextSnapshot(String platformInstructions, List<String> referenceData) {
    private static final ContextSnapshot EMPTY = new ContextSnapshot("", List.of());

    public ContextSnapshot {
        Objects.requireNonNull(platformInstructions, "platform instructions");
        referenceData = List.copyOf(referenceData);
        for (Object reference : referenceData) {
            if (!(reference instanceof String)) {
                throw new IllegalArgumentException("Expected reference text");
            }
        }
    }

    public static ContextSnapshot of(String platformInstructions, List<String> referenceData) {
        return new ContextSnapshot(platformInstructions, referenceData);
    }

    public static ContextSnapshot empty() {
        return EMPTY;
    }

    @Override
    public String toString() {
        return "ContextSnapshot[redacted]";
    }
}
