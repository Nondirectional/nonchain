package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.core.RunId;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Host-supplied information for one tool invocation. Never part of the model's argument schema. */
public final class ToolContext {
    private final RunId runId;
    private final SessionKey session;
    private final CancellationToken cancellation;
    private final Map<ResourceKey<?>, Object> resources;

    ToolContext(Run run) {
        runId = run.id;
        session = run.session.key();
        cancellation = run.cancellation;
        resources = run.request.resources();
    }

    public RunId runId() {
        return runId;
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
