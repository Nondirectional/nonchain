package com.non.chain.agent;

import java.util.Objects;

/** Per-request input guard and output reservation for an Agent. */
public final class TokenBudget {

    private final int reservedOutputTokens;
    private final RequestTokenEstimator estimator;

    private TokenBudget(int reservedOutputTokens, RequestTokenEstimator estimator) {
        if (reservedOutputTokens <= 0) {
            throw new AgentContextException(AgentContextException.Code.INVALID_TOKEN_BUDGET);
        }
        this.reservedOutputTokens = reservedOutputTokens;
        this.estimator = Objects.requireNonNull(estimator, "estimator");
    }

    /** Uses a local text-only estimate based on the cl100k_base encoding. */
    public static TokenBudget of(int reservedOutputTokens) {
        return of(reservedOutputTokens, DefaultRequestTokenEstimator.INSTANCE);
    }

    public static TokenBudget of(int reservedOutputTokens, RequestTokenEstimator estimator) {
        return new TokenBudget(reservedOutputTokens, estimator);
    }

    public int reservedOutputTokens() {
        return reservedOutputTokens;
    }

    RequestTokenEstimator estimator() {
        return estimator;
    }
}
