package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;

import java.util.Objects;
import java.util.concurrent.CancellationException;

/** Dispatch and record one model call, followed by its complete group of tool actions. */
final class StepExecutor {
    private final ToolDispatcher tools;
    private final RequestPlanner planner;

    StepExecutor(ToolDispatcher tools, RequestPlanner planner) {
        this.tools = tools;
        this.planner = planner;
    }

    Step execute(Run run) {
        var snapshot = tools.discover(run);
        var request = ModelRequest.builder().messages(run.state.messages()).tools(snapshot.schemas())
                .privateContext(run.privateContext).cancellation(run.cancellation).build();
        var model = run.spec.model();
        boolean streaming = run.request.streaming();
        int number = run.state.completedSteps() + 1;
        // An over-budget request must not create a model span or publish ModelStarted.
        var measured = planner.preflight(run, request);
        ModelResponse response;
        var span = run.recorder.model(number);
        try (span) {
            run.emit(new RunEvent.ModelStarted(run.id, number));
            try {
                var prepared = planner.forDispatch(run, request, measured);
                prepared.throwIfCancelled();
                run.state.beginCall();
                response = Objects.requireNonNull(streaming ? model.stream(prepared, run::delta)
                        : model.generate(prepared), "model response");
                run.observeCancellation();
                span.modelResponse(run.state, prepared.messages().size(), response, streaming);
            } catch (Throwable failure) {
                boolean cancelled = (failure instanceof CancellationException || run.observeCancellation())
                        && run.signalFailure() == null;
                if (cancelled) {
                    run.control.cancel();
                    span.cancelled();
                }
                run.emit(new RunEvent.ModelFailed(run.id, number, cancelled));
                throw failure;
            }
        }
        run.emit(new RunEvent.ModelFinished(run.id, number, response.stopReason()));
        var actions = snapshot.execute(run, number, span.id, response.toolCalls());
        return new Step(number, response, actions);
    }
}
