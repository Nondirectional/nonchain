package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.core.RunId;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.atomic.AtomicInteger;

/** Synchronizes control decisions, never the host callbacks, provider calls or waits. */
final class RunControl {
    final RunId id = RunId.create();
    final RunEvents events = new RunEvents();
    private final RunControl parent;
    private final AtomicInteger approvals;
    private final CompletableFuture<RunResult> completion = new CompletableFuture<>();
    private final List<String> steering = new ArrayList<>();
    private final Set<Thread> toolWorkers = ConcurrentHashMap.newKeySet();
    private volatile RunStatus status = RunStatus.PENDING;
    private volatile boolean cancelled;
    private volatile boolean delegationRefused;
    private volatile boolean failed;
    private volatile RuntimeException signalFailure;
    private volatile Thread runner;
    private RunResult finishing;
    private boolean closing;

    RunControl() {
        this(null);
    }

    RunControl(RunControl parent) {
        this.parent = parent;
        approvals = parent == null ? new AtomicInteger() : parent.approvals;
    }

    RunStatus status() {
        var current = status;
        return current == RunStatus.RUNNING && approvals.get() > 0 ? RunStatus.WAITING_APPROVAL : current;
    }

    void enterApproval() {
        approvals.incrementAndGet();
    }

    void leaveApproval() {
        approvals.decrementAndGet();
    }

    // Only the loss of an indispensable grant ends other pending approvals. A single rejection is local.
    void refuseDelegation() {
        delegationRefused = true;
    }

    boolean delegationRefused() {
        return delegationRefused || (parent != null && parent.delegationRefused());
    }

    synchronized void begin() {
        if (status != RunStatus.PENDING) {
            throw new IllegalStateException("Run already started");
        }
        runner = Thread.currentThread();
        status = RunStatus.RUNNING;
    }

    CancellationToken combine(CancellationToken external) {
        // A live read by the model is not a delivery decision. A peer can fail during a blocking read.
        return () -> {
            if (cancelled || failed) {
                return true;
            }
            return externalCancelled(external) || cancelled || failed;
        };
    }

    /** Tool workers can consume a one-shot signal. Remember its origin before the handler unwinds. */
    CancellationToken workerSignal(CancellationToken external) {
        return () -> failed || observeCancellation(external) || failed;
    }

    /** Check the real host signal at delivery boundaries, even while the group is draining after a failure. */
    boolean observeCancellation(CancellationToken external) {
        if (!cancelled && signalFailure == null && externalCancelled(external)) {
            synchronized (this) {
                // A worker failure closes admission, but cannot hide a real cancellation of an in-flight action.
                if (!closing || (failed && !status.terminal())) {
                    cancelled = true;
                }
            }
        }
        return cancelled;
    }

    @SuppressWarnings("removal")
    private boolean externalCancelled(CancellationToken external) {
        var hidden = TraceScope.hideForeign(id);
        try (hidden) {
            return external.isCancelled();
        } catch (CancellationException stop) {
            cancel();
            return true;
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            // Even a nonfatal Error can arrive between an external handler and its outcome record.
            failSignal(failure instanceof RuntimeException ex ? ex
                    : new RuntimeException("Cancellation signal failed", failure));
            return false;
        }
    }

    boolean cancelled() {
        return cancelled;
    }

    RuntimeException signalFailure() {
        return signalFailure;
    }

    private synchronized void failSignal(RuntimeException failure) {
        if (!closing && !cancelled) {
            signalFailure = failure;
            failWorkers();
        }
    }

    boolean workersFailed() {
        return failed;
    }

    /** Ask in-flight workers to stop, without converting a failure into user cancellation. */
    synchronized void failWorkers() {
        failed = true;
        closeControls();
    }

    synchronized boolean cancel() {
        if (closing || cancelled) {
            return false;
        }
        cancelled = true;
        return true;
    }

    synchronized boolean steer(String message) {
        if (message == null || message.isBlank()) {
            throw new IllegalArgumentException("Missing steering message");
        }
        if (closing || cancelled) {
            return false;
        }
        steering.add(message);
        return true;
    }

    /** Linearization point for admitting a new step versus accepting cancellation. */
    synchronized List<String> beginStep() {
        if (cancelled) {
            throw new CancellationException("Run cancelled");
        }
        var messages = List.copyOf(steering);
        steering.clear();
        return messages;
    }

    /** A steer accepted before this decision prevents a normal return until another step. */
    synchronized boolean acceptAnswer() {
        if (!steering.isEmpty() || cancelled) {
            return false;
        }
        closing = true;
        return true;
    }

    synchronized boolean closeControls() {
        closing = true;
        steering.clear();
        return cancelled;
    }

    RunResult complete(RunResult result, Runnable releaseSlot) {
        finishing = result;
        status = result.status();
        try {
            // Publish the status before another run can be admitted, then allow a terminal listener to submit.
            if (releaseSlot != null) {
                releaseSlot.run();
            }
            events.publish(new RunEvent.Terminal(id, result.status(), result.steps().size()));
        } finally {
            signalFailure = null; // Do not retain the host's diagnostic on a completed handle.
            runner = null;
            completion.complete(result);
        }
        return result;
    }

    void enterToolWorker() {
        toolWorkers.add(Thread.currentThread());
        if (parent != null) {
            parent.enterToolWorker();
        }
    }

    void leaveToolWorker() {
        toolWorkers.remove(Thread.currentThread());
        if (parent != null) {
            parent.leaveToolWorker();
        }
    }

    RunResult await() {
        if (toolWorkers.contains(Thread.currentThread())) {
            throw new IllegalStateException("A tool cannot wait for its own run");
        }
        if (Thread.currentThread() == runner) {
            if (finishing == null) {
                throw new IllegalStateException("A run cannot wait for itself");
            }
            return finishing;
        }
        return completion.join();
    }
}
