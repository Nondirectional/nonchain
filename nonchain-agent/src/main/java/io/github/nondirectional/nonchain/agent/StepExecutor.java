package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;

/** Builds a request from trusted instructions, the verified session and this user's message. */
final class StepExecutor {
    private final ToolDispatcher tools;

    StepExecutor(ToolDispatcher tools) {
        this.tools = tools;
    }

    Step execute(Run run) {
        var snapshot = tools.discover(run);
        var request = ModelRequest.builder().messages(run.state.messages()).tools(snapshot.schemas())
                .privateContext(run.request.privateContext()).cancellation(run.cancellation).build();
        var model = run.spec.model();
        boolean streaming = run.request.streaming();
        int number = run.state.completedSteps() + 1;
        ModelResponse response;
        var span = run.recorder.model(number);
        try (span) {
            run.emit(new RunEvent.ModelStarted(run.id, number));
            try {
                var prepared = prepare(model, run, request, streaming);
                run.skills.checkBeforeSend(run);
                prepared.throwIfCancelled();
                run.state.beginCall();
                response = Objects.requireNonNull(streaming ? model.stream(prepared, run::delta)
                        : model.generate(prepared), "model response");
                run.observeCancellation();
                span.modelResponse(request, prepared.messages().size(), response, streaming);
            } catch (RuntimeException | Error failure) {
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

    /** Both the initial request and the adapter's normalized input must fit the advertised capabilities. */
    private static ModelRequest prepare(ChatModel model, Run run, ModelRequest original, boolean streaming) {
        original.throwIfCancelled();
        var before = Limits.read(model, run.state);
        var feature = ModelCapabilities.Feature.MULTIPLE_SYSTEM_MESSAGES;
        boolean multiple = before.config.capabilities().supports(feature) && before.published.supports(feature);
        var request = run.skills.inject(run, original, multiple);
        var resolved = before.resolve(request, streaming);
        resolved.throwIfCancelled();
        var prepared = model.prepare(resolved);
        request.throwIfCancelled();
        if (prepared.privateContext() != request.privateContext()
                || prepared.cancellation() != request.cancellation()
                || !prepared.tools().equals(request.tools())
                || !Objects.equals(prepared.outputSchema(), request.outputSchema())
                || !actions(prepared).equals(actions(request))) {
            throw new IllegalStateException("Model preparation changed the request scope");
        }
        // Custom implementations can narrow either declaration between calls or while preparing input.
        var after = Limits.read(model, run.state);
        if (!after.equals(before)) {
            after.resolve(request, streaming);
        }
        // A single Skill after a tool group also requires support for non-leading system messages.
        if ((multiple && run.skills.hasSystemInstruction())
                || prepared.messages().stream().filter(m -> m.role() == Message.Role.SYSTEM).limit(2).count() == 2) {
            after.require(feature);
        }
        return after.resolve(prepared, streaming);
    }

    private record Limits(ModelConfig config, ModelCapabilities published) {
        static Limits read(ChatModel model, RunState state) {
            var config = model.config();
            var published = model.capabilities();
            state.contextWindow(published.contextWindow());
            return new Limits(config, published);
        }

        void require(ModelCapabilities.Feature feature) {
            config.capabilities().require(feature);
            published.require(feature);
        }

        ModelRequest resolve(ModelRequest request, boolean streaming) {
            if (streaming) {
                require(ModelCapabilities.Feature.STREAMING);
            }
            var resolved = request.resolve(config);
            return published.equals(config.capabilities()) ? resolved
                    : resolved.resolve(new ModelConfig(config.model(), published));
        }
    }

    private static List<Message> actions(ModelRequest request) {
        var messages = request.messages();
        for (int i = 0; i < messages.size(); i++) {
            var message = messages.get(i);
            if (message.role() == Message.Role.TOOL) {
                throw new IllegalArgumentException("Unexpected tool result");
            }
            for (var call : message.toolCalls()) {
                if (++i >= messages.size() || !call.id().equals(messages.get(i).toolCallId())) {
                    throw new IllegalArgumentException("Missing or out-of-order tool result");
                }
            }
        }
        return messages.stream().filter(m -> m.role() == Message.Role.TOOL || !m.toolCalls().isEmpty()).toList();
    }
}
