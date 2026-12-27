package io.github.nondirectional.nonchain.agent;

import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentSkipListMap;

/** Per-parent records, ordered by the original step and position even with parallel tool workers. */
final class ChildRuns {
    private final Run parent;
    private final Telemetry telemetry;
    private final TokenBudget budget;
    private final BackgroundQueue.Limits limits;
    private BackgroundQueue queue;
    private volatile boolean stopping;
    private final ConcurrentHashMap<String, ChildTask> background = new ConcurrentHashMap<>();
    private final ConcurrentSkipListMap<Long, ChildTask> records = new ConcurrentSkipListMap<>();

    ChildRuns(Run parent, Telemetry telemetry, TokenBudget budget, BackgroundQueue.Limits limits) {
        this.limits = limits;
        queue = new BackgroundQueue(limits);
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
            queue.submit(task);
            String id = task.link.runId().toString();
            background.put(id, task);
            return new ToolResult.Success(id);
        }
        task.execute();
        return task.deliver();
    }

    ChildTask find(Object id) {
        return id instanceof String key ? background.get(key) : null;
    }

    long newDeadline() {
        return queue.newDeadline();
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

    ToolResult checkHistoryBefore(int step, Run worker) {
        // Only preceding groups have been appended to the parent's history snapshot.
        for (var source : records.headMap(index(step, 1)).values()) {
            var stopped = source.checkHistorySource(step, worker);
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
        var batch = records.values().stream().filter(ChildTask::pending).toList();
        queue.collect(batch);
        queue = new BackgroundQueue(limits);
        for (var task : batch) {
            parent.cancellation.throwIfCancelled();
            var outcome = task.deliver();
            if (outcome instanceof ToolResult.Denied denied) {
                // The original tool already returned its ID. This refusal belongs to delivery only.
                parent.emit(new RunEvent.ToolDenied(parent.id, task.link.step(), task.link.position(), denied.code()));
            }
            parent.state.join(task.link, outcome);
        }
    }

    List<ChildRun> finish() {
        // No callbacks or waits under the parent control lock. Wait for admitted handlers to relinquish resources.
        stopping = true;
        queue.close();
        return records.values().stream().map(ChildTask::summary).toList();
    }
}
