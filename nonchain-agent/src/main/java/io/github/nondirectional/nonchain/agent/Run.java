package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

/** Execution-local scope. Never installed in a thread local or retained by a shared definition. */
final class Run {
    final RunId id = RunId.create();
    final AgentSpec spec;
    final RunRequest request;
    final Session session;
    final RunState state = new RunState();

    Run(AgentSpec spec, RunRequest request, Session session) {
        if (!SessionKey.of(spec, request).equals(session.key())) {
            throw new IllegalArgumentException("Session does not belong to this request");
        }
        this.spec = spec;
        this.request = request;
        this.session = session;
    }
}
