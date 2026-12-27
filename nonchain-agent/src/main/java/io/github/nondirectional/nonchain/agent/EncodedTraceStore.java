package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Objects;
import java.util.Optional;

/** Adapter for stores of complete, versioned JSON trace documents. */
public abstract class EncodedTraceStore implements TraceStore {
    @Override
    public final void save(SessionKey owner, RunTrace trace) {
        Objects.requireNonNull(owner, "owner");
        if (trace != null) {
            write(owner, trace.runId().toString(), TraceCodec.encode(trace));
        }
    }

    @Override
    public final Optional<RunTrace> find(SessionKey owner, RunId runId) {
        Objects.requireNonNull(owner, "owner");
        if (runId == null) {
            return Optional.empty();
        }
        return read(owner, runId.toString()).map(json -> {
            var trace = TraceCodec.decode(json);
            if (!runId.equals(trace.runId())) {
                throw new IllegalArgumentException("Mismatched trace ID");
            }
            return trace;
        });
    }

    /** Atomically replace the trace under exactly this owner and canonical ID. */
    protected abstract void write(SessionKey owner, String runId, String json);

    /** Return a trace only when both the complete owner and the ID match. */
    protected abstract Optional<String> read(SessionKey owner, String runId);
}
