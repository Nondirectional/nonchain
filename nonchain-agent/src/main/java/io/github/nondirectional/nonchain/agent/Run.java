package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.ModelDelta;

/** Execution-local scope. Never installed in a thread local or retained by a shared definition. */
final class Run {
    final RunId id = RunId.create();
    final AgentSpec spec;
    final RunRequest request;
    final Session session;
    final RunState state;
    private boolean started;

    Run(AgentSpec spec, RunRequest request, Session session) {
        if (!SessionKey.of(spec, request).equals(session.key())) {
            throw new IllegalArgumentException("Session does not belong to this request");
        }
        this.spec = spec;
        this.request = request;
        this.session = session;
        state = new RunState(spec, request, session);
    }

    synchronized void begin() {
        if (started) {
            throw new IllegalStateException("Run already started");
        }
        started = true;
    }

    void emit(RunEvent event) {
        try {
            request.events().accept(event);
        } catch (RuntimeException ignored) {
            // A progress listener cannot change this run's outcome.
        }
    }

    void delta(ModelDelta delta) {
        request.cancellation().throwIfCancelled();
        if (delta instanceof ModelDelta.Text text) {
            state.appendText(text.value());
            try {
                request.text().accept(text.value());
            } catch (RuntimeException ignored) {
                // Delivery is best effort. The returned model response remains authoritative.
            }
            request.cancellation().throwIfCancelled();
        }
    }
}
