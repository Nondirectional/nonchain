package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.function.Consumer;

/** Access to one running request. Only share this handle with authorized callers. */
public final class RunHandle {
    public interface Subscription extends AutoCloseable {
        /** Stop future deliveries. A callback already in progress can finish. */
        @Override
        void close();
    }

    private final RunControl control;

    RunHandle(RunControl control) {
        this.control = control;
    }

    public RunId runId() {
        return control.id;
    }

    public RunStatus status() {
        return control.status();
    }

    /** Replay progress since start and receive subsequent events in order. */
    public Subscription subscribe(Consumer<RunEvent> listener) {
        return control.events.subscribe(listener);
    }

    /** Wait for the same terminal result each time. A running step cannot wait on itself. */
    public RunResult await() {
        return control.await();
    }

    /** Request cooperative cancellation. Returns false after the first request or once closing. */
    public boolean cancel() {
        return control.cancel();
    }

    /** Enqueue a user message for the next step, subject to cancellation and normal limits. */
    public boolean steer(String message) {
        return control.steer(message);
    }
}
