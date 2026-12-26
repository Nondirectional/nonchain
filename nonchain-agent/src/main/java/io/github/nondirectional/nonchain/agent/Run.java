package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.ModelDelta;

/** Execution-local scope. Never installed in a thread local or retained by a shared definition. */
final class Run {
    final RunControl control = new RunControl();
    final RunId id = control.id;
    final AgentSpec spec;
    final RunRequest request;
    final Session session;
    final RunState state;
    final CancellationToken cancellation;

    Run(AgentSpec spec, RunRequest request, Session session) {
        this(spec, request, session, false);
    }

    Run(AgentSpec spec, RunRequest request, Session session, boolean controlled) {
        if (!SessionKey.of(spec, request).equals(session.key())) {
            throw new IllegalArgumentException("Session does not belong to this request");
        }
        this.spec = spec;
        this.request = request;
        this.session = session;
        state = new RunState(spec, request, session);
        cancellation = controlled ? control.combine(request.cancellation()) : request.cancellation();
        control.events.subscribe(request.events());
    }

    void emit(RunEvent event) {
        control.events.publish(event);
    }

    RunResult finish(RunResult result) {
        if (control.closeControls()) {
            result = state.finish(id, RunStatus.CANCELLED);
        }
        return control.complete(result);
    }

    /** Never leave awaiters stranded if an asynchronous worker exits outside normal exception handling. */
    void onWorkerFailure() {
        if (!control.status().terminal()) {
            finish(state.fail(id, RunFailure.WORKER_ERROR));
        }
    }

    void delta(ModelDelta delta) {
        cancellation.throwIfCancelled();
        if (delta instanceof ModelDelta.Text text) {
            state.appendText(text.value());
            Observers.deliver(() -> request.text().accept(text.value()));
            cancellation.throwIfCancelled();
        }
    }
}
