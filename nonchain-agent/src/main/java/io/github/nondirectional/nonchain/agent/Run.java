package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelDelta;

import java.util.List;

/** Execution-local scope. Never installed in a thread local or retained by a shared definition. */
final class Run {
    final RunControl control;
    final ChildRuns children;
    final ChildTask origin;
    final RunSkills skills = new RunSkills();
    final RunId id;
    final AgentSpec spec;
    final RunRequest request;
    final ContextProvider contextProvider;
    final boolean privateContext;
    final ContextCompactor compactor;
    ContextSelection selection = ContextSelection.FULL;
    ContextSnapshot context = ContextSnapshot.empty();
    Session session;
    List<Message> inheritedHistory = List.of();
    final RunState state;
    final RunRecorder recorder;
    final CancellationToken cancellation;
    final CancellationToken workerCancellation;
    private final Runnable releaseSlot;

    Run(AgentSpec spec, RunRequest request, Session session) {
        this(spec, request, session, Telemetry.off(), null);
    }

    Run(AgentSpec spec, RunRequest request, Session session, Telemetry telemetry, Runnable releaseSlot) {
        this(spec, request, session, telemetry, releaseSlot, null, null);
    }

    Run(AgentSpec spec, RunRequest request, Session session, Telemetry telemetry, Runnable releaseSlot,
        ContextProvider contextProvider, ContextCompactor compactor) {
        this(spec, request, session, telemetry, releaseSlot, contextProvider, compactor, null, null, BackgroundQueue.DEFAULTS);
    }

    Run(AgentSpec spec, RunRequest request, Session session, Telemetry telemetry, Runnable releaseSlot,
        ContextProvider contextProvider, ContextCompactor compactor, TokenBudget budget, ChildTask origin,
        BackgroundQueue.Limits background) {
        this.origin = origin;
        control = origin == null ? new RunControl() : origin.control;
        id = control.id;
        children = spec.delegations().names().isEmpty() ? null : new ChildRuns(this, telemetry, budget, background);
        this.compactor = compactor;
        this.contextProvider = contextProvider;
        privateContext = children != null || origin != null || compactor != null || contextProvider != null
                || request.privateContext();
        this.spec = spec;
        this.request = request;
        this.session = owned(SessionKey.of(spec, request), session);
        state = new RunState(spec, request, children);
        recorder = new RunRecorder(id, this.session.key(), telemetry,
                !privateContext && request.allowContentRecording());
        this.releaseSlot = releaseSlot;
        cancellation = control.combine(request.cancellation());
        workerCancellation = control.workerSignal(request.cancellation());
        control.events.subscribe(request.events());
    }

    List<Message> history() {
        return inheritedHistory.isEmpty() ? session.transcript().entries() : inheritedHistory;
    }

    /** Only the driver may replace the initial snapshot, before admitting any step. */
    void load(SessionStore store) {
        session = owned(session.key(), store.load(session.key()));
    }

    private static Session owned(SessionKey key, Session snapshot) {
        if (snapshot == null || !key.equals(snapshot.key())) {
            throw new IllegalArgumentException("Session does not belong to this request");
        }
        // Equal values establish ownership, but policies must receive this request's authenticated identity.
        return new Session(key, snapshot.version(), snapshot.transcript());
    }

    /** Decide before observers run. A reset of the host's signal cannot reopen this run. */
    boolean observeCancellation() {
        return control.observeCancellation(request.cancellation());
    }

    RuntimeException signalFailure() {
        return control.signalFailure();
    }

    void requireDelegation() {
        if (children != null) {
            children.requireDeliveredAccess();
        }
        if (origin != null) {
            origin.requireAccess(this);
        }
    }

    void emit(RunEvent event) {
        control.events.publish(event);
    }

    RunResult finish(RunResult result) {
        if (control.closeControls()) {
            result = state.finish(id, RunStatus.CANCELLED);
        }
        if (children != null) {
            var summaries = children.finish();
            if (!control.cancelled() && state.effects.failure() != null) {
                result = state.fail(id, state.effects.failure());
            }
            result = result.withChildren(summaries);
        }
        recorder.finish(result, origin == null ? null : origin.link);
        return control.complete(result, releaseSlot);
    }

    /** Never leave awaiters stranded if an asynchronous worker exits outside normal exception handling. */
    void onWorkerFailure() {
        if (!control.status().terminal()) {
            var scope = recorder.resumeRoot();
            try (scope) {
                finish(state.fail(id, RunFailure.WORKER_ERROR));
            }
        }
    }

    void delta(ModelDelta delta) {
        cancellation.throwIfCancelled();
        if (delta instanceof ModelDelta.Text text) {
            state.appendText(text.value());
            if (request.text() != null) {
                Observers.deliver(() -> request.text().accept(text.value()));
            }
        } else if (delta instanceof ModelDelta.Thinking thought && request.thinking() != null) {
            Observers.deliver(() -> request.thinking().accept(thought.value()));
        }
        cancellation.throwIfCancelled();
    }
}
