package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.ModelDelta;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicReference;

/** Execution-local scope. Never installed in a thread local or retained by a shared definition. */
final class Run {
    final RunControl control = new RunControl();
    final RunId id = control.id;
    final AgentSpec spec;
    final RunRequest request;
    final Session session;
    final RunState state;
    final RunRecorder recorder;
    final CancellationToken cancellation;
    private final Runnable releaseSlot;
    private final AtomicReference<RuntimeException> signalFailure = new AtomicReference<>();

    Run(AgentSpec spec, RunRequest request, Session session) {
        this(spec, request, session, Telemetry.off(), null);
    }

    Run(AgentSpec spec, RunRequest request, Session session, Telemetry telemetry, Runnable releaseSlot) {
        if (!SessionKey.of(spec, request).equals(session.key())) {
            throw new IllegalArgumentException("Session does not belong to this request");
        }
        this.spec = spec;
        this.request = request;
        this.session = session;
        state = new RunState(spec, request, session);
        recorder = new RunRecorder(id, session.key(), telemetry, request.allowContentRecording());
        this.releaseSlot = releaseSlot;
        cancellation = releaseSlot == null ? request.cancellation() : control.combine(request.cancellation());
        control.events.subscribe(request.events());
    }

    /** Decide before observers run. A reset of the host's signal cannot reopen this run. */
    boolean observeCancellation() {
        if (control.cancelled() || signalFailure.get() != null) {
            return control.cancelled();
        }
        var hidden = TraceScope.hideForeign(id);
        try (hidden) {
            if (cancellation.isCancelled()) {
                control.cancel();
            }
        } catch (CancellationException cancelled) {
            control.cancel();
        } catch (RuntimeException failure) {
            // Keep a successful response or action. Stop new work and report the failure after recording the step.
            signalFailure.compareAndSet(null, failure);
            control.closeControls();
        }
        return control.cancelled();
    }

    RuntimeException signalFailure() {
        return signalFailure.get();
    }

    void emit(RunEvent event) {
        control.events.publish(event);
    }

    RunResult finish(RunResult result) {
        if (control.closeControls()) {
            result = state.finish(id, RunStatus.CANCELLED);
        }
        recorder.finish(result);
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
