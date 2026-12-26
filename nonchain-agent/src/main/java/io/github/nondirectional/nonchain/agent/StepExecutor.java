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

    /** Reject an unsuitable model before accessing the host's private data source. */
    static void checkContextSupport(Run run) {
        var limits = Limits.read(run.spec.model(), run.state);
        limits.require(ModelCapabilities.Feature.PRIVATE_CONTEXT);
        if (run.request.streaming()) {
            limits.require(ModelCapabilities.Feature.STREAMING);
        }
    }

    Step execute(Run run) {
        var snapshot = tools.discover(run);
        var request = ModelRequest.builder().messages(run.state.messages()).tools(snapshot.schemas())
                .privateContext(run.privateContext).cancellation(run.cancellation).build();
        var model = run.spec.model();
        boolean streaming = run.request.streaming();
        int number = run.state.completedSteps() + 1;
        ModelResponse response;
        var span = run.recorder.model(number);
        try (span) {
            run.emit(new RunEvent.ModelStarted(run.id, number));
            try {
                var prepared = prepare(model, run, request, streaming);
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

    /** Both the initial request and the adapter's normalized input must fit the advertised capabilities. */
    private static ModelRequest prepare(ChatModel model, Run run, ModelRequest original, boolean streaming) {
        original.throwIfCancelled();
        // Complete reauthorization before reading the limits that guard access to the private input.
        run.skills.retainAuthorized(run, original);
        var before = Limits.read(model, run.state);
        run.skills.checkAccess(run);
        var feature = ModelCapabilities.Feature.MULTIPLE_SYSTEM_MESSAGES;
        boolean multiple = before.config.capabilities().supports(feature) && before.published.supports(feature);
        var context = ContextAssembler.assemble(run, original, multiple);
        var request = original.toBuilder().messages(context.messages()).build();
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
        if (run.contextProvider != null) {
            context.checkPrivateInput(prepared.messages());
        }
        // Recheck both model declarations between Skill checks. Either host callback can
        // block while the other permission changes, in either direction.
        run.skills.checkAccess(run);
        var after = Limits.read(model, run.state);
        if (!after.equals(before)) {
            after.resolve(request, streaming);
        }
        // A single Skill after a tool group also requires support for non-leading system messages.
        if ((multiple && run.skills.hasSystemInstruction()) || multipleSystems(request) || multipleSystems(prepared)) {
            after.require(feature);
        }
        var checked = after.resolve(prepared, streaming);
        run.skills.checkAccess(run);
        return checked;
    }

    private static boolean multipleSystems(ModelRequest request) {
        return request.messages().stream().filter(m -> m.role() == Message.Role.SYSTEM).limit(2).count() == 2;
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
        Transcript.checkToolGroups(messages);
        return messages.stream().filter(m -> m.role() == Message.Role.TOOL || !m.toolCalls().isEmpty()).toList();
    }
}
