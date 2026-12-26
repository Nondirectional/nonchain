package io.github.nondirectional.nonchain.agent;

import java.util.Optional;

/** Host-supplied information for one tool invocation. Never part of the model's argument schema. */
public final class ToolContext extends RunContext {
    private final String idempotencyKey;

    ToolContext(Run run) {
        this(run, null);
    }

    ToolContext(Run run, ToolEffect operation) {
        super(run);
        idempotencyKey = operation == null ? null : operation.idempotencyKey();
    }

    /** Present only for a specific call of a tool declared with side effects. Pass it to the external service. */
    public Optional<String> idempotencyKey() {
        return Optional.ofNullable(idempotencyKey);
    }

    @Override
    public String toString() {
        return "ToolContext[redacted]";
    }
}
