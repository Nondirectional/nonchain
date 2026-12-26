package io.github.nondirectional.nonchain.model;

/** Reported token counts for one request. Unknown counts are absent at the response level. */
public record TokenUsage(long inputTokens, long outputTokens) {
    public TokenUsage {
        if (inputTokens < 0 || outputTokens < 0) {
            throw new IllegalArgumentException("Token counts must not be negative");
        }
        Math.addExact(inputTokens, outputTokens);
    }

    public long totalTokens() {
        return inputTokens + outputTokens;
    }

    public TokenUsage plus(TokenUsage other) {
        return new TokenUsage(Math.addExact(inputTokens, other.inputTokens),
                Math.addExact(outputTokens, other.outputTokens));
    }
}
