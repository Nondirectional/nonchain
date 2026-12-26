package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.core.RunId;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;

/** Authenticated host scope for one run. Its identity and resources never come from model arguments. */
public sealed class RunContext permits ToolContext {
    private final RunId runId;
    private final SessionKey session;
    private final CancellationToken cancellation;
    private final Map<ResourceKey<?>, Object> resources;

    RunContext(Run run) {
        runId = run.id;
        session = run.session.key();
        cancellation = run.workerCancellation;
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
        return "RunContext[redacted]";
    }
}
