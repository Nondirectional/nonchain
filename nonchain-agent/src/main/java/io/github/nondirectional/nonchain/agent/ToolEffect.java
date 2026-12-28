package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Objects;
import java.util.UUID;

/** Host-only progress of a declared external operation. Coordinates follow the model's original call order. */
public record ToolEffect(RunId runId, int step, int position, String toolName, Status status,
                         String idempotencyKey) {
    public enum Status {
        /** Reserved before the final authorization check. If this is the last durable state, reconcile first. */
        PENDING,
        /** The handler was not invoked. */
        NOT_STARTED,
        /** The handler returned, independently of the business result, formatting or later transformations. */
        RETURNED,
        /** The handler did not return normally. Do not infer that the external system rolled back. */
        UNKNOWN
    }

    // The same coordinates are public in events and traces. They must not reveal the host key.
    ToolEffect(RunId runId, int step, int position, String toolName, Status status) {
        this(runId, step, position, toolName, status, UUID.randomUUID().toString());
    }

    public ToolEffect {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(status, "status");
        if (step < 1 || position < 1 || toolName == null || toolName.isBlank()
                || idempotencyKey == null || idempotencyKey.isBlank()) {
            throw new IllegalArgumentException("Invalid tool operation");
        }
    }

    long index() {
        return ToolAction.index(step, position);
    }

    ToolEffect withStatus(Status value) {
        return new ToolEffect(runId, step, position, toolName, value, idempotencyKey);
    }

    @Override
    public String toString() {
        return "ToolEffect[step=" + step + ", position=" + position + ", status=" + status + "]";
    }
}
