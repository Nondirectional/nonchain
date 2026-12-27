package io.github.nondirectional.nonchain.agent;

/**
 * One preflight measurement, separate from actual usage reported by the provider.
 * A rejected input has a step number even though the step was never executed.
 */
public record TokenEstimate(int step, long inputTokens, long inputLimitTokens, int reservedOutputTokens,
                            int maxOutputTokens) {
    public TokenEstimate {
        if (step < 1 || inputTokens < 0 || inputLimitTokens < 1 || reservedOutputTokens < 1
                || inputLimitTokens > Long.MAX_VALUE - reservedOutputTokens
                || maxOutputTokens < 1 || maxOutputTokens > reservedOutputTokens) {
            throw new IllegalArgumentException("Invalid token estimate or limits");
        }
    }

    public boolean fits() {
        return inputTokens <= inputLimitTokens;
    }
}
