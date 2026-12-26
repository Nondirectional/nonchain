package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

/** A stack entry owned by the current thread. A null entry hides an enclosing trace. */
final class TraceScope implements AutoCloseable {
    private static final ThreadLocal<TraceScope> CURRENT = new ThreadLocal<>();
    private final TraceScope previous;
    private final TraceContext context;
    private boolean closed;

    TraceScope(TraceContext context) {
        previous = CURRENT.get();
        this.context = context;
        CURRENT.set(this);
    }

    static TraceContext current() {
        var scope = CURRENT.get();
        return scope == null ? null : scope.context;
    }

    /** A callback may be invoked from a worker or subscriber with another run on its stack. */
    static TraceScope hideForeign(RunId runId) {
        var active = current();
        return active == null || active.runId().equals(runId) ? null : new TraceScope(null);
    }

    @Override
    public void close() {
        if (closed) {
            return;
        }
        if (CURRENT.get() != this) {
            throw new IllegalStateException("Trace scopes must close on their owner in reverse order");
        }
        if (previous == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(previous);
        }
        closed = true;
    }
}
