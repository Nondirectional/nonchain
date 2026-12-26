package io.github.nondirectional.nonchain.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/** Run-local replay log. Each listener has at most one thread delivering its ordered history. */
final class RunEvents {
    private final List<RunEvent> history = new ArrayList<>();
    private final List<Cursor> listeners = new ArrayList<>();
    private boolean ended;

    RunHandle.Subscription subscribe(Consumer<RunEvent> listener) {
        var cursor = new Cursor(Objects.requireNonNull(listener, "listener"));
        synchronized (this) {
            if (!ended) {
                listeners.add(cursor);
            }
        }
        cursor.drain();
        return cursor;
    }

    void publish(RunEvent event) {
        List<Cursor> recipients;
        synchronized (this) {
            if (ended) {
                throw new IllegalStateException("Cannot publish progress after termination");
            }
            history.add(event);
            recipients = List.copyOf(listeners);
            if (event instanceof RunEvent.Terminal) {
                ended = true;
                listeners.clear();
            }
        }
        recipients.forEach(Cursor::drain);
    }

    private final class Cursor implements RunHandle.Subscription {
        private Consumer<RunEvent> listener;
        private int next;
        private boolean delivering;

        Cursor(Consumer<RunEvent> listener) {
            this.listener = listener;
        }

        void drain() {
            synchronized (RunEvents.this) {
                if (delivering || listener == null) {
                    return;
                }
                delivering = true;
            }
            while (true) {
                Consumer<RunEvent> callback;
                RunEvent event;
                synchronized (RunEvents.this) {
                    if (next == history.size() || listener == null) {
                        delivering = false;
                        if (ended) {
                            listener = null;
                        }
                        return;
                    }
                    callback = listener;
                    event = history.get(next++);
                }
                var hidden = TraceScope.hideForeign(event.runId());
                try (hidden) {
                    Observers.deliver(() -> callback.accept(event));
                }
            }
        }

        @Override
        public void close() {
            synchronized (RunEvents.this) {
                listener = null;
                listeners.remove(this);
            }
        }
    }
}
