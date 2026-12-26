package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.concurrent.CancellationException;
import java.util.function.BiConsumer;

/** One driver for blocking and streaming models. Only the outermost call publishes a terminal event. */
final class RunEngine {
    private final StepExecutor executor;
    private final BiConsumer<RunId, RuntimeException> diagnostics;

    RunEngine() {
        this(ToolDispatcher.NONE, (id, failure) -> {});
    }

    RunEngine(ToolDispatcher tools, BiConsumer<RunId, RuntimeException> diagnostics) {
        executor = new StepExecutor(tools);
        this.diagnostics = diagnostics;
    }

    RunResult execute(Run run) {
        run.begin();
        run.emit(new RunEvent.Started(run.id));
        RunResult result;
        try {
            result = advance(run);
        } catch (CancellationException cancelled) {
            result = run.state.finish(run.id, RunStatus.CANCELLED);
        } catch (RuntimeException failure) {
            diagnose(run, failure);
            result = run.state.fail(run.id, RunFailure.MODEL_ERROR);
        }
        run.emit(new RunEvent.Terminal(run.id, result.status(), result.steps().size()));
        return result;
    }

    private RunResult advance(Run run) {
        var state = run.state;
        var cancellation = run.request.cancellation();
        cancellation.throwIfCancelled();
        // Retain the published window even when the first step cannot be prepared.
        // StepExecutor reads fresh limits for dispatch. This observation never authorizes a call.
        try {
            state.contextWindow(run.spec.model().capabilities().contextWindow());
        } catch (RuntimeException failure) {
            if (run.request.modelCallBudget() != 0) {
                throw failure;
            }
        }
        while (true) {
            cancellation.throwIfCancelled();
            int completed = state.completedSteps();
            if (completed >= run.spec.maxSteps() + run.spec.graceTurns()) {
                return state.finish(run.id, RunStatus.STEP_LIMIT_REACHED);
            }
            if (completed >= run.request.modelCallBudget()) {
                return state.finish(run.id, RunStatus.BUDGET_EXCEEDED);
            }
            if (completed == run.spec.maxSteps()) {
                state.wrapUp();
            }
            run.emit(new RunEvent.StepStarted(run.id, completed + 1));
            cancellation.throwIfCancelled();
            var step = executor.execute(run);
            state.record(step);
            var reason = step.response().stopReason();
            run.emit(new RunEvent.StepFinished(run.id, step.number(), reason));
            cancellation.throwIfCancelled();
            if (step.toolResults().stream().anyMatch(action -> action.result() instanceof ToolResult.Cancelled)) {
                return state.finish(run.id, RunStatus.CANCELLED);
            }
            switch (reason) {
                case STOP -> {
                    return state.finish(run.id, RunStatus.COMPLETED);
                }
                case TOOL_CALLS -> { /* next step sees the complete call/result group */ }
                case LENGTH, CONTENT_FILTER, OTHER -> {
                    return state.fail(run.id, RunFailure.INCOMPLETE_RESPONSE);
                }
            }
        }
    }

    private void diagnose(Run run, RuntimeException failure) {
        if (!run.request.privateContext()) {
            try {
                diagnostics.accept(run.id, failure);
            } catch (RuntimeException ignored) {
                // A diagnostic sink cannot mask the original outcome or prevent termination.
            }
        }
    }
}
