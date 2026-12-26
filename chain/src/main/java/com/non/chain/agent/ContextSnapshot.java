package com.non.chain.agent;

import java.util.List;
import java.util.Objects;

/** Run-local platform instructions and untrusted reference strings. */
public final class ContextSnapshot {

    private static final ContextSnapshot EMPTY = new ContextSnapshot("", List.of());

    private final String platformInstructions;
    private final List<String> referenceData;

    private ContextSnapshot(String platformInstructions, List<String> referenceData) {
        this.platformInstructions = Objects.requireNonNull(platformInstructions, "platformInstructions");
        this.referenceData = List.copyOf(referenceData);
    }

    public static ContextSnapshot empty() {
        return EMPTY;
    }

    /** Supply platform-controlled instructions separately from user-editable reference data. */
    public static ContextSnapshot of(String platformInstructions, List<String> referenceData) {
        return new ContextSnapshot(platformInstructions, referenceData);
    }

    public String platformInstructions() {
        return platformInstructions;
    }

    public List<String> referenceData() {
        return referenceData;
    }

    @Override
    public String toString() {
        return "ContextSnapshot";
    }
}
