package io.github.nondirectional.nonchain.agent;

import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

/** One admitted invocation. The original arguments never leave the run's private authorization checks. */
final class ChildTask {
    static final ToolResult.Denied MISSING = new ToolResult.Denied(ToolResult.DenialCode.TOOL_TARGET_NOT_FOUND);

    /** Step zero denotes a temporary join. Only explicit reads add a second grant to the original one. */
    private record Delivery(int step, ToolAccess raw, ToolAccess effective) {}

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
    private volatile Delivery delivered;
    private volatile boolean selectingHistory;
    private volatile RunResult result;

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
        child = new Run(target.agent(), request, session, telemetry, null, null, parent.compactor, budget, this,
                BackgroundQueue.DEFAULTS);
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
        return check(parent);
    }

    ToolResult checkWorker() {
        return check(child);
    }

    private ToolResult check(Run worker) {
        var stopped = checkGrant(worker);
        if (stopped != null || !selectingHistory) {
            return stopped;
        }
        // The selector and any later summary may contain results delivered in earlier steps.
        return parent.children.checkHistoryBefore(link.step(), worker);
    }

    ToolResult checkHistorySource(int step, Run worker) {
        // The receipt belongs to the read step, which may be much later than the spawn.
        var receipt = delivered;
        return receipt != null && receipt.step() > 0 && receipt.step() < step ? checkGrant(worker) : null;
    }

    private ToolResult checkGrant(Run worker) {
        var stopped = ToolDispatcher.stopped(parent);
        if (stopped != null) {
            return stopped;
        }
        if (refused.get() == null) {
            var hidden = TraceScope.hideForeign(parent.id);
            try (hidden) {
                var scope = worker == parent ? raw.context() : new ToolContext(parent, worker);
                stopped = dispatcher.checkDelegation(worker, raw.inContext(scope), effective.inContext(scope), link);
                var receipt = delivered;
                if (stopped == null && receipt != null && receipt.raw() != null) {
                    stopped = dispatcher.checkCandidateAndCall(worker, receipt.raw().inContext(scope),
                            receipt.effective().inContext(scope));
                }
            }
            // A policy that cooperatively stopped with this worker did not revoke the parent's grant.
            if (worker != parent && worker.control.cancelled()) {
                return new ToolResult.Cancelled();
            }
            if (stopped instanceof ToolResult.Denied denial) {
                refused.compareAndSet(null, denial);
            } else if (stopped != null) {
                return stopped;
            }
        }
        return refused.get();
    }

    void requireAccess(Run worker) {
        var stopped = check(worker);
        if (stopped instanceof ToolResult.Denied) {
            throw new Refused();
        }
        if (stopped != null) {
            throw new CancellationException("Parent stopped");
        }
    }

    void execute() {
        try {
            if (parent.children.stopping() || control.cancelled() || checkWorker() != null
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

    boolean await(long deadline) {
        try {
            while (finished.getCount() != 0) {
                parent.cancellation.throwIfCancelled();
                long remaining = deadline - System.nanoTime();
                if (remaining <= 0) {
                    return false;
                }
                finished.await(Math.min(remaining, TimeUnit.MILLISECONDS.toNanos(50)), TimeUnit.NANOSECONDS);
            }
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            parent.control.cancel();
            throw new CancellationException("Child wait interrupted");
        }
        parent.cancellation.throwIfCancelled();
        return true;
    }

    void checkDelivered() {
        if (delivered != null) {
            requireAccess(parent);
        }
    }

    ToolResult checkControl(ToolAccess request, ToolAccess bound) {
        var stopped = check();
        return stopped == null ? dispatcher.checkCandidateAndCall(parent, request, bound) : stopped;
    }

    ToolResult handleControl(int step, ToolAccess request, ToolAccess bound) {
        var stopped = checkControl(request, bound);
        if (stopped != null) {
            return stopped;
        }
        if (DelegationCatalog.STEER.equals(bound.toolName())) {
            if (!control.steer((String) bound.arguments().get("message"))) {
                return MISSING;
            }
            return dispatcher.publishChild(() -> checkControl(request, bound), parent, bound, "ACCEPTED");
        }
        if (Boolean.TRUE.equals(bound.arguments().get("waitForCompletion"))) {
            boolean done = await(parent.children.newDeadline());
            stopped = checkControl(request, bound);
            if (stopped != null) {
                return stopped;
            }
            if (!done) {
                return new ToolResult.Failed("TIMEOUT");
            }
        } else if (finished.getCount() != 0) {
            // A terminal listener can still be running. Only the latch makes the result available.
            String status = control.status() == RunStatus.PENDING ? "PENDING" : "RUNNING";
            return dispatcher.publishChild(() -> checkControl(request, bound), parent, bound, status);
        }
        return deliver(new Delivery(step, request, bound));
    }

    ToolResult deliver() {
        return deliver(new Delivery(link.background() ? 0 : link.step(), null, null));
    }

    private ToolResult deliver(Delivery receipt) {
        if (!consumed.compareAndSet(false, true)) {
            return MISSING;
        }
        var stopped = receipt.raw() == null ? check() : checkControl(receipt.raw(), receipt.effective());
        if (stopped != null) {
            return stopped;
        }
        ToolResult outcome;
        if (result.status() != RunStatus.COMPLETED) {
            // A child-only cancellation does not cancel its parent. Partial text is never a successful answer.
            outcome = new ToolResult.Failed(result.status().name());
        } else if (receipt.raw() == null) {
            outcome = dispatcher.publishChild(this::check, parent, effective.forChild(link.runId()), result.output());
        } else {
            outcome = dispatcher.publishChild(() -> checkControl(receipt.raw(), receipt.effective()),
                    parent, receipt.effective(), result.output());
        }
        if (outcome instanceof ToolResult.Executed) {
            delivered = receipt;
        }
        return outcome;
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
