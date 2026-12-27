package io.github.nondirectional.nonchain.agent;

import java.util.Map;
import java.util.Objects;

/** A completed operation. IDs are local to one run. Position identifies a tool within its step. */
public record TraceSpan(long id, long parentId, Kind kind, int step, int position, Outcome outcome,
                        long startedAtMillis, long durationNanos, Map<String, Object> attributes) {
    public enum Kind { RUN, MODEL, TOOL, COMPACTION }
    public enum Outcome { OK, ERROR, DENIED, CANCELLED, STOPPED }

    public TraceSpan {
        Objects.requireNonNull(kind, "kind");
        Objects.requireNonNull(outcome, "outcome");
        boolean shape = switch (kind) {
            case RUN -> parentId == 0 && step == 0 && position == 0;
            case MODEL, COMPACTION -> parentId > 0 && step > 0 && position == 0;
            case TOOL -> parentId > 0 && step > 0 && position > 0;
        };
        if (!shape || id < 1 || parentId >= id || durationNanos < 0 || startedAtMillis < 0) {
            throw new IllegalArgumentException("Invalid trace span");
        }
        attributes = TraceValues.freeze(attributes);
    }

    static Outcome outcome(RunStatus status) {
        return switch (status) {
            case COMPLETED -> Outcome.OK;
            case CANCELLED -> Outcome.CANCELLED;
            case FAILED -> Outcome.ERROR;
            case BUDGET_EXCEEDED, STEP_LIMIT_REACHED -> Outcome.STOPPED;
            default -> throw new IllegalArgumentException("Expected terminal status");
        };
    }

    @Override
    public String toString() {
        return "TraceSpan[id=" + id + ", kind=" + kind + ", outcome=" + outcome + "]";
    }
}
