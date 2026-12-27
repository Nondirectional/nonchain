package io.github.nondirectional.nonchain.examples.agent;

import io.github.nondirectional.nonchain.model.*;

import java.util.function.Function;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;

/** Only the model replies are scripted. The runtime still prepares and validates each request. */
final class LocalModel extends AbstractChatModel {
    private final Function<ModelRequest, ModelResponse> reply;

    LocalModel(Function<ModelRequest, ModelResponse> reply) {
        super(new ModelConfig("local", ModelCapabilities.of(8192, 1024,
                TOOLS, PRIVATE_CONTEXT, MEASURABLE_INPUT, MULTIPLE_SYSTEM_MESSAGES)));
        this.reply = reply;
    }

    @Override
    protected ModelResponse doGenerate(ModelRequest request) {
        request.throwIfCancelled();
        return reply.apply(request);
    }
}
