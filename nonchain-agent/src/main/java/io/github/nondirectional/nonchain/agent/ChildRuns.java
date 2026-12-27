package io.github.nondirectional.nonchain.agent;

import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Per-parent records, ordered by the original step and position even with parallel tool workers. */
final class ChildRuns {
    private final Run parent;
    private final Telemetry telemetry;
    private final TokenBudget budget;
    private volatile boolean stopping;
    private final ExecutorService queue = Executors.newSingleThreadExecutor(
            Thread.ofVirtual().inheritInheritableThreadLocals(false).factory());
    private final ConcurrentSkipListMap<Long, ChildTask> records = new ConcurrentSkipListMap<>();

    ChildRuns(Run parent, Telemetry telemetry, TokenBudget budget) {
        this.parent = parent;
        this.telemetry = telemetry;
        this.budget = budget;
    }

    ToolResult submit(int step, int position, ToolExecutor dispatcher, ToolAccess raw, ToolAccess effective) {
        var task = new ChildTask(parent, step, position, dispatcher, raw, effective, telemetry, budget);
        var stopped = task.check();
        if (stopped != null) {
            return stopped;
        }
        if (records.putIfAbsent(index(step, position), task) != null) {
            return new ToolResult.Failed();
        }
        task.progress(null);
        if (task.link.background()) {
            stopped = task.check();
            if (stopped != null) {
                task.control.cancel();
                task.execute();
                return task.deliver();
            }
            queue.execute(task::runInBackground);
            return new ToolResult.Success(task.link.runId().toString());
        }
        task.execute();
        return task.deliver();
    }

    static long index(int step, int position) {
        return ((long) step << 32) | position;
    }

    boolean isReceipt(int step, int position, String content) {
        var task = records.get(index(step, position));
        return task != null && task.link.background() && task.link.runId().toString().equals(content);
    }

    void requireDeliveredAccess() {
        records.values().forEach(ChildTask::checkDelivered);
    }

    ToolResult checkHistoryBefore(int step) {
        // Only preceding groups have been appended to the parent's history snapshot.
        for (var source : records.headMap(index(step, 1)).values()) {
            var stopped = source.checkHistorySource();
            if (stopped != null) {
                return stopped;
            }
        }
        return null;
    }

    boolean stopping() {
        return stopping;
    }

    boolean pending() {
        return records.values().stream().anyMatch(ChildTask::pending);
    }

    void collect() {
        for (var task : records.values()) {
            if (task.pending()) {
                task.await();
                parent.state.join(task.link, task.deliver());
            }
        }
    }

    List<ChildRun> finish() {
        // No callbacks or waits under the parent control lock. Wait for admitted handlers to relinquish resources.
        stopping = true;
        records.values().forEach(task -> task.control.cancel());
        queue.close();
        return records.values().stream().map(ChildTask::summary).toList();
    }
}
