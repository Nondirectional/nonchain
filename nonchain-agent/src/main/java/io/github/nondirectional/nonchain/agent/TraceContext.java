package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Objects;
import java.util.Optional;

/** Correlation only. No user identity, tools, mutable span data or host resources. */
public record TraceContext(RunId runId, long spanId) {
    public TraceContext {
        Objects.requireNonNull(runId, "runId");
        if (spanId <= 0) {
            throw new IllegalArgumentException("Missing span ID");
        }
    }

    public static Optional<TraceContext> current() {
        return Optional.ofNullable(TraceScope.current());
    }
}
