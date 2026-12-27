package io.github.nondirectional.nonchain.agent;

import java.util.ArrayDeque;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

/** A parent owns one FIFO per batch. Only admission and slot accounting run under the monitor. */
final class BackgroundQueue implements AutoCloseable {
    record Limits(int parallelism, long waitNanos) {}
    static final Limits DEFAULTS = new Limits(1, TimeUnit.SECONDS.toNanos(60));

    private final Limits limits;
    private final ArrayDeque<ChildTask> waiting = new ArrayDeque<>();
    private final Set<ChildTask> active = new HashSet<>();
    private final ExecutorService workers = Executors.newThreadPerTaskExecutor(
            Thread.ofVirtual().inheritInheritableThreadLocals(false).factory());
    private boolean closed;
    private boolean collecting;
    private long deadline;

    BackgroundQueue(Limits limits) {
        this.limits = limits;
    }

    synchronized void submit(ChildTask task) {
        if (closed || collecting) {
            throw new IllegalStateException("Background queue is draining");
        }
        waiting.addLast(task);
        admit();
    }

    private void admit() {
        if (closed || active.size() >= limits.parallelism() || waiting.isEmpty()
                || (collecting && deadline - System.nanoTime() <= 0)) {
            return;
        }
        var task = waiting.removeFirst();
        active.add(task);
        workers.execute(() -> {
            try {
                task.runInBackground();
            } finally {
                release(task);
            }
        });
    }

    private synchronized void release(ChildTask task) {
        active.remove(task);
        admit();
    }

    long newDeadline() {
        return System.nanoTime() + limits.waitNanos();
    }

    /** No tool group is executing while the driver collects. Stop the whole batch before any delivery callbacks. */
    void collect(List<ChildTask> batch) {
        synchronized (this) {
            deadline = newDeadline();
            collecting = true;
        }
        for (var task : batch) {
            if (!task.await(deadline)) {
                break;
            }
        }
        close();
    }

    @Override
    public void close() {
        List<ChildTask> queued;
        synchronized (this) {
            closed = true;
            queued = List.copyOf(waiting);
            waiting.clear();
            active.forEach(task -> task.control.cancel());
        }
        // Terminal observers and trace stores can call back into the host.
        for (var task : queued) {
            task.control.cancel();
            task.execute();
        }
        workers.close();
    }
}
