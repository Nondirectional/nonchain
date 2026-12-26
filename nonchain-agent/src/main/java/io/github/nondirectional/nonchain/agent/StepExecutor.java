package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Builds a request from trusted instructions, the verified session and this user's message. */
final class StepExecutor {
    Step execute(Run run, ModelCapabilities capabilities) {
        var messages = new ArrayList<Message>();
        if (!run.spec.instructions().isBlank()) {
            messages.add(Message.system(run.spec.instructions()));
        }
        messages.addAll(run.session.transcript().entries());
        messages.add(run.request.input());
        var request = ModelRequest.builder().messages(messages)
                .privateContext(run.request.privateContext()).cancellation(run.request.cancellation()).build();
        var model = run.spec.model();
        var prepared = prepare(model, capabilities, request);
        prepared.throwIfCancelled();
        var response = model.generate(prepared);
        return new Step(run.state.nextStep(), response);
    }

    /** Both the initial request and the adapter's normalized input must fit the advertised capabilities. */
    private static ModelRequest prepare(ChatModel model, ModelCapabilities capabilities, ModelRequest request) {
        request.throwIfCancelled();
        var config = model.config();
        var published = capabilities.equals(config.capabilities()) ? config
                : new ModelConfig(config.model(), capabilities);
        var resolved = resolve(request, config, published);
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
        if (prepared.messages().stream().filter(m -> m.role() == Message.Role.SYSTEM).limit(2).count() == 2) {
            config.capabilities().require(ModelCapabilities.Feature.MULTIPLE_SYSTEM_MESSAGES);
            capabilities.require(ModelCapabilities.Feature.MULTIPLE_SYSTEM_MESSAGES);
        }
        return resolve(prepared, config, published);
    }

    private static ModelRequest resolve(ModelRequest request, ModelConfig config, ModelConfig published) {
        var resolved = request.resolve(config);
        return published == config ? resolved : resolved.resolve(published);
    }

    private static List<Message> actions(ModelRequest request) {
        return request.messages().stream().filter(m -> m.role() == Message.Role.TOOL
                || !m.toolCalls().isEmpty()).toList();
    }
}
