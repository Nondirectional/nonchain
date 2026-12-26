package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.core.RunId;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Host-supplied information for one tool invocation. Never part of the model's argument schema. */
public final class ToolContext {
    private final RunId runId;
    private final String idempotencyKey;
    private final SessionKey session;
    private final CancellationToken cancellation;
    private final Map<ResourceKey<?>, Object> resources;

    ToolContext(Run run) {
        this(run, null);
    }

    ToolContext(Run run, ToolEffect operation) {
        runId = run.id;
        idempotencyKey = operation == null ? null : operation.idempotencyKey();
        session = run.session.key();
        cancellation = run.workerCancellation;
        resources = run.request.resources();
    }

    public RunId runId() {
        return runId;
    }

    /** Present only for a specific call of a tool declared with side effects. Pass it to the external service. */
    public Optional<String> idempotencyKey() {
        return Optional.ofNullable(idempotencyKey);
    }

    public RunIdentity identity() {
        return session.identity();
    }

    public SessionKey session() {
        return session;
    }

    public CancellationToken cancellation() {
        return cancellation;
    }

    public <T> Optional<T> get(ResourceKey<T> key) {
        Objects.requireNonNull(key, "resource key");
        return Optional.ofNullable(resources.get(key)).map(key::checked);
    }

    public <T> T require(ResourceKey<T> key) {
        return get(key).orElseThrow(() -> new IllegalStateException("Resource unavailable"));
    }

    @Override
    public String toString() {
        return "ToolContext[redacted]";
    }
}
