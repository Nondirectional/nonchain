package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.core.RunId;

/** Host-supplied information for one tool invocation. Never part of the model's argument schema. */
public final class ToolContext {
    private final RunId runId;
    private final SessionKey session;
    private final CancellationToken cancellation;

    ToolContext(Run run) {
        runId = run.id;
        session = run.session.key();
        cancellation = run.cancellation;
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

    @Override
    public String toString() {
        return "ToolContext[redacted]";
    }
}
