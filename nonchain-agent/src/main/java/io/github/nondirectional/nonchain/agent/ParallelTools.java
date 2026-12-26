package io.github.nondirectional.nonchain.agent;

import java.util.List;
import java.util.concurrent.ExecutorCompletionService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntFunction;

/** One group. Refill a free slot on completion, without waiting for earlier positions. */
final class ParallelTools {
    private ParallelTools() {}

    static List<ToolAction> execute(Run run, int count, int limit, IntFunction<ToolAction> action) {
        var results = new ToolAction[count];
        var threads = Thread.ofVirtual().inheritInheritableThreadLocals(false).factory();
        boolean interrupted = false;
        try (var workers = Executors.newThreadPerTaskExecutor(threads)) {
            var completed = new ExecutorCompletionService<Void>(workers);
            int submitted = 0;
            int received = 0;
            while (received < count) {
                while (submitted < count && submitted - received < limit) {
                    int index = submitted++;
                    completed.submit(() -> {
                        run.control.enterToolWorker();
                        var scope = run.recorder.resumeRoot();
                        try (scope) {
                            results[index] = action.apply(index);
                        } finally {
                            run.control.leaveToolWorker();
                        }
                    }, null);
                }
                try {
                    check(completed.take(), run.control);
                    received++;
                } catch (InterruptedException stop) {
                    // Preserve the complete group. In-flight handlers observe cancellation cooperatively.
                    interrupted = true;
                    run.control.cancel();
                }
            }
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
        return List.of(results);
    }

    private static void check(Future<Void> completed, RunControl control) {
        // Ordinary tool failures have already become ToolResults. Never swallow a worker's fatal error.
        if (completed.state() == Future.State.FAILED) {
            // Executor.close() waits for the remaining tasks. Signal them before leaving the group.
            control.failWorkers();
            var failure = completed.exceptionNow();
            if (failure instanceof Error error) {
                throw error;
            }
            throw new IllegalStateException("Tool worker failed", failure);
        }
        completed.resultNow();
    }
}
