package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;

/** One driver for blocking and streaming models. Only the outermost call publishes a terminal event. */
final class RunEngine {
    private final StepExecutor executor;
    private final RequestPlanner planner;
    private final SessionStore sessions;
    private final BiConsumer<RunId, RuntimeException> diagnostics;

    RunEngine() {
        this(ToolDispatcher.NONE, (id, failure) -> {});
    }

    RunEngine(ToolDispatcher tools, BiConsumer<RunId, RuntimeException> diagnostics) {
        this(tools, diagnostics, null, null);
    }

    RunEngine(ToolDispatcher tools, BiConsumer<RunId, RuntimeException> diagnostics, SessionStore sessions,
              TokenBudget budget) {
        this.sessions = sessions;
        planner = new RequestPlanner(tools, budget);
        executor = new StepExecutor(tools, planner);
        this.diagnostics = diagnostics;
    }

    RunResult execute(Run run) {
        run.control.begin();
        var scope = run.recorder.enter();
        try (scope) {
            run.emit(new RunEvent.Started(run.id));
            run.request.deliverNotices(run.id);
            return run.finish(outcome(run));
        }
    }

    @SuppressWarnings("removal")
    private RunResult outcome(Run run) {
        try {
            return advance(run);
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Error failure) {
            // A synchronous adapter may attach private content to an assertion or linkage error.
            if (!run.privateContext) {
                throw failure;
            }
            return run.state.fail(run.id, RunFailure.WORKER_ERROR);
        } catch (Throwable failure) {
            // Adapters in other JVM languages can throw checked exceptions across the Java interface.
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            boolean stopped = failure instanceof CancellationException || run.observeCancellation();
            var signalFailure = run.signalFailure();
            if (stopped && signalFailure == null) {
                return run.state.finish(run.id, RunStatus.CANCELLED);
            }
            if (signalFailure == null && failure instanceof ChildTask.Refused) {
                return run.state.fail(run.id, RunFailure.DELEGATION_DENIED);
            }
            if (signalFailure == null && failure instanceof TokenBudget.Stop limit) {
                return limit.finish(run);
            }
            diagnose(run, signalFailure == null ? failure : signalFailure);
            return run.state.fail(run.id, RunFailure.MODEL_ERROR);
        }
    }

    @SuppressWarnings("removal")
    private RunResult advance(Run run) {
        var state = run.state;
        var cancellation = run.cancellation;
        cancellation.throwIfCancelled();
        run.requireDelegation();
        // Initial metadata survives a quota or session exit. It never authorizes a call.
        try {
            planner.observeWindow(run);
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            if (run.request.modelCallBudget() != 0) {
                throw failure;
            }
            // The window is optional metadata. No model can be called on this path.
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        }
        if (sessions != null && run.request.modelCallBudget() > 0) {
            run.requireDelegation();
            cancellation.throwIfCancelled();
            try {
                run.load(sessions);
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable failure) {
                // A store can have its own cancelled dependency. Only the run's signal stops this run.
                cancellation.throwIfCancelled();
                diagnose(run, failure);
                return state.fail(run.id, RunFailure.SESSION_LOAD_ERROR);
            }
            if (run.session.version() == Long.MAX_VALUE) {
                // The required next version is impossible. Do not start side effects for this run.
                cancellation.throwIfCancelled();
                return state.fail(run.id, RunFailure.SESSION_WRITE_ERROR);
            }
        }
        if ((run.contextProvider != null || run.origin != null) && run.request.modelCallBudget() > 0) {
            cancellation.throwIfCancelled();
            planner.checkContextSupport(run);
            cancellation.throwIfCancelled();
            try {
                if (run.origin != null) {
                    run.origin.loadInput();
                } else {
                    run.context = Objects.requireNonNull(run.contextProvider.load(new RunContext(run)));
                }
            } catch (ChildTask.Refused denied) {
                throw denied;
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable failure) {
                if (failure instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
                cancellation.throwIfCancelled();
                return state.fail(run.id, RunFailure.CONTEXT_LOAD_ERROR);
            }
        }
        while (true) {
            cancellation.throwIfCancelled();
            run.requireDelegation();
            int completed = state.completedSteps();
            if (completed >= run.spec.maxSteps() + run.spec.graceTurns()) {
                return state.finish(run.id, RunStatus.STEP_LIMIT_REACHED);
            }
            if (state.modelCalls() >= run.request.modelCallBudget()) {
                return state.finish(run.id, RunStatus.BUDGET_EXCEEDED);
            }
            state.addSteering(run.control.beginStep());
            if (completed == run.spec.maxSteps()) {
                state.wrapUp();
            }
            run.emit(new RunEvent.StepStarted(run.id, completed + 1));
            cancellation.throwIfCancelled();
            var step = executor.execute(run);
            state.record(step);
            run.skills.complete(run, step);
            var reason = step.response().stopReason();
            boolean stopped;
            try {
                stopped = step.toolResults().stream().anyMatch(action -> action.result() instanceof ToolResult.Cancelled)
                        || run.observeCancellation();
                if (stopped) {
                    run.control.cancel();
                }
            } finally {
                run.emit(new RunEvent.StepFinished(run.id, step.number(), reason));
            }
            if (stopped) {
                return state.finish(run.id, RunStatus.CANCELLED);
            }
            var failure = run.signalFailure();
            if (failure != null) {
                throw failure;
            }
            var effectFailure = state.effects.failure();
            if (effectFailure != null) {
                return state.fail(run.id, effectFailure);
            }
            cancellation.throwIfCancelled();
            switch (reason) {
                case STOP -> {
                    if (run.children != null && run.children.pending()) {
                        // An answer with pending work requires another step. Never wait if that step cannot run.
                        if (state.completedSteps() < run.spec.maxSteps() + run.spec.graceTurns()
                                && state.modelCalls() < run.request.modelCallBudget()) {
                            run.children.collect();
                        }
                        continue;
                    }
                    run.requireDelegation();
                    if (run.control.acceptAnswer()) {
                        return commit(run);
                    }
                }
                case TOOL_CALLS -> { /* next step sees the complete call/result group */ }
                case LENGTH, CONTENT_FILTER, OTHER -> {
                    return state.fail(run.id, RunFailure.INCOMPLETE_RESPONSE);
                }
            }
        }
    }

    /** Answer acceptance closes controls, but completion still depends on the host's acknowledgment. */
    @SuppressWarnings("removal")
    private RunResult commit(Run run) {
        if (sessions != null) {
            var snapshot = run.session;
            try {
                long expected = Math.incrementExact(snapshot.version());
                long version = sessions.append(snapshot.key(), snapshot.version(), run.state.additions());
                if (version != expected) {
                    throw new IllegalStateException("Invalid session commit acknowledgment");
                }
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable failure) {
                diagnose(run, failure);
                var error = failure instanceof SessionConflictException
                        ? RunFailure.SESSION_CONFLICT : RunFailure.SESSION_WRITE_ERROR;
                return run.state.fail(run.id, error);
            }
        }
        return run.state.finish(run.id, RunStatus.COMPLETED);
    }

    private void diagnose(Run run, Throwable failure) {
        if (!run.privateContext) {
            var detail = failure instanceof RuntimeException exception ? exception
                    : new RuntimeException("Run dependency failed", failure);
            Observers.deliver(() -> diagnostics.accept(run.id, detail));
        }
    }
}
