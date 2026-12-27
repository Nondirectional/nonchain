package io.github.nondirectional.nonchain.agent;

import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** One admitted invocation. The original arguments never leave the run's private authorization checks. */
final class ChildTask {
    final RunControl control;
    final ChildLink link;
    final Delegation target;
    private final Run parent;
    private final ToolExecutor dispatcher;
    private final ToolAccess raw;
    private final ToolAccess effective;
    private final AtomicReference<ToolResult.Denied> refused = new AtomicReference<>();
    private final RunEngine engine;
    private final Run child;
    private final ChildInput input;
    private final ToolAuthorization narrowed;
    private final CountDownLatch finished = new CountDownLatch(1);
    private final AtomicBoolean consumed = new AtomicBoolean();
    private volatile boolean exposed;
    private boolean selectingHistory;
    private RunResult result;

    ChildTask(Run parent, int step, int position, ToolExecutor dispatcher, ToolAccess raw, ToolAccess effective,
              Telemetry telemetry, TokenBudget budget) {
        this.parent = parent;
        this.dispatcher = dispatcher;
        this.raw = raw;
        this.effective = effective;
        target = parent.spec.delegations().get(effective.target().orElseThrow());
        control = new RunControl(parent.control);
        link = new ChildLink(parent.id, control.id, step, position,
                Boolean.TRUE.equals(effective.arguments().get("background")));
        String task = (String) effective.arguments().get("task");
        var request = parent.request.child(target, task, this::parentStopped, this::progress);
        var session = Session.empty(SessionKey.of(target.agent(), request));
        child = new Run(target.agent(), request, session, telemetry, null, null, parent.compactor, budget, this);
        input = new ChildInput(parent, target);
        narrowed = dispatcher.restrictedTo(this);
        engine = new RunEngine(dispatcher.forChild(target, narrowed), (id, failure) -> {}, target.sessions, budget);
    }

    private boolean parentStopped() {
        // A child effect failure also stops the parent. Do not interpret that signal as a user cancellation.
        return control.workersFailed() ? parent.observeCancellation()
                : parent.children.stopping() || parent.workerCancellation.isCancelled();
    }

    void stopEffects(boolean recording) {
        parent.state.effects.stopTree(parent, recording);
    }

    void loadInput() {
        selectingHistory = target.history != null && child.session.transcript().entries().isEmpty();
        input.load(parent, child, target, narrowed);
    }

    void progress(RunEvent event) {
        parent.request.report(new ChildProgress(link, Optional.ofNullable(event)));
    }

    /** Recheck both the immutable submitted action and its concrete record. Remember the first refusal. */
    ToolResult check() {
        var stopped = checkGrant();
        if (stopped != null || !selectingHistory) {
            return stopped;
        }
        // The selector and any later summary may contain results delivered in earlier steps.
        return parent.children.checkHistoryBefore(link.step());
    }

    ToolResult checkHistorySource() {
        // Do not recursively walk the same history when several children inherited it.
        return exposed && !link.background() ? checkGrant() : null;
    }

    private ToolResult checkGrant() {
        var stopped = ToolDispatcher.stopped(parent);
        if (stopped != null) {
            return stopped;
        }
        if (refused.get() == null) {
            var hidden = TraceScope.hideForeign(parent.id);
            try (hidden) {
                stopped = dispatcher.checkDelegation(parent, raw, effective, link);
            }
            if (stopped instanceof ToolResult.Denied denial) {
                refused.compareAndSet(null, denial);
            } else if (stopped != null) {
                return stopped;
            }
        }
        return refused.get();
    }

    void requireAccess() {
        var stopped = check();
        if (stopped instanceof ToolResult.Denied) {
            throw new Refused();
        }
        if (stopped != null) {
            throw new CancellationException("Parent stopped");
        }
    }

    void execute() {
        try {
            if (parent.children.stopping() || control.cancelled() || check() != null
                    || parent.children.stopping() || control.cancelled()) {
                cancelBeforeStart();
                return;
            }
            result = engine.execute(child);
        } finally {
            if (result == null) {
                result = child.state.fail(child.id, RunFailure.WORKER_ERROR);
            }
            finished.countDown();
        }
    }

    private void cancelBeforeStart() {
        var scope = child.recorder.enter();
        try (scope) {
            result = child.finish(child.state.finish(child.id, RunStatus.CANCELLED));
        }
    }

    void runInBackground() {
        parent.control.enterToolWorker();
        try {
            execute();
        } finally {
            parent.control.leaveToolWorker();
        }
    }

    boolean pending() {
        return link.background() && !consumed.get();
    }

    void await() {
        try {
            while (!finished.await(50, TimeUnit.MILLISECONDS)) {
                parent.cancellation.throwIfCancelled();
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            parent.control.cancel();
            throw new CancellationException("Child wait interrupted");
        }
        parent.cancellation.throwIfCancelled();
    }

    void checkDelivered() {
        if (exposed) {
            requireAccess();
        }
    }

    ToolResult deliver() {
        if (!consumed.compareAndSet(false, true)) {
            return new ToolResult.Denied(ToolResult.DenialCode.TOOL_TARGET_NOT_FOUND);
        }
        var outcome = delivery();
        exposed = outcome instanceof ToolResult.Executed;
        return outcome;
    }

    private ToolResult delivery() {
        var stopped = check();
        if (stopped != null) {
            return stopped;
        }
        if (result.status() != RunStatus.COMPLETED) {
            // A child-only cancellation does not cancel its parent. Partial text is never a successful answer.
            return new ToolResult.Failed(result.status().name());
        }
        return dispatcher.publishChild(this, parent, effective.forChild(link.runId()), result.output());
    }

    ChildRun summary() {
        if (result == null) {
            // An executor can discard unstarted tasks when its owner is interrupted during shutdown.
            cancelBeforeStart();
        }
        return new ChildRun(link, result.status(), child.state.attemptedCalls(), result.usage(), result.contextWindow());
    }

    static final class Refused extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
    }
}
