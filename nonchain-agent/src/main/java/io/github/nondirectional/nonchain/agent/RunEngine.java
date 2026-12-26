package io.github.nondirectional.nonchain.agent;

import java.util.concurrent.CancellationException;

/** Stateless driver shared by all requests in a runtime. */
final class RunEngine {
    private final StepExecutor executor = new StepExecutor();

    RunResult execute(Run run) {
        var state = run.state;
        try {
            run.request.cancellation().throwIfCancelled();
            var capabilities = run.spec.model().capabilities();
            state.contextWindow(capabilities.contextWindow());
            var step = executor.execute(run, capabilities);
            state.record(step);
            run.request.cancellation().throwIfCancelled();
            return switch (step.response().stopReason()) {
                case STOP -> state.finish(run.id, RunStatus.COMPLETED);
                case TOOL_CALLS -> state.fail(run.id, RunFailure.UNEXPECTED_TOOL_CALL);
                case LENGTH, CONTENT_FILTER, OTHER -> state.fail(run.id, RunFailure.INCOMPLETE_RESPONSE);
            };
        } catch (CancellationException cancelled) {
            return state.finish(run.id, RunStatus.CANCELLED);
        } catch (RuntimeException failure) {
            return state.fail(run.id, RunFailure.MODEL_ERROR);
        }
    }
}
