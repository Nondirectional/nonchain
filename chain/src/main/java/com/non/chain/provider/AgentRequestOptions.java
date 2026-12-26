package com.non.chain.provider;

import com.non.chain.agent.AgentContextException;

import java.util.Objects;
import java.util.function.BooleanSupplier;

/** Execution options that apply only to the current Agent model request. */
public final class AgentRequestOptions {

    private final int maxOutputTokens;
    private final boolean privateContext;
    private final BooleanSupplier cancelled;

    private AgentRequestOptions(int maxOutputTokens, boolean privateContext, BooleanSupplier cancelled) {
        if (maxOutputTokens < 0) {
            throw new IllegalArgumentException("maxOutputTokens must be nonnegative");
        }
        this.maxOutputTokens = maxOutputTokens;
        this.privateContext = privateContext;
        this.cancelled = cancelled;
    }

    public static AgentRequestOptions of(int maxOutputTokens, boolean privateContext) {
        return new AgentRequestOptions(maxOutputTokens, privateContext, null);
    }

    /** Creates options for a request owned by cancellable work. */
    public static AgentRequestOptions of(int maxOutputTokens, boolean privateContext, BooleanSupplier cancelled) {
        return new AgentRequestOptions(maxOutputTokens, privateContext, Objects.requireNonNull(cancelled, "cancelled"));
    }

    /** A zero cap leaves the adapter's configured output limit in effect. */
    public int maxOutputTokens() {
        return maxOutputTokens;
    }

    /** Indicates that adapter-level content callbacks and logging must be suppressed. */
    public boolean privateContext() {
        return privateContext;
    }

    /**
     * Check after request preparation, immediately before submitting to the transport.
     * Throws a fixed failure when the owning run has cancelled this request.
     */
    public void checkActive() {
        if (cancelled != null && cancelled.getAsBoolean()) {
            throw new AgentContextException(AgentContextException.Code.RUN_CANCELLED);
        }
    }

    @Override
    public String toString() {
        return "AgentRequestOptions";
    }
}
