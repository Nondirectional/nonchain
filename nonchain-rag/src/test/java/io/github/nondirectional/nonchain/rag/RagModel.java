package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.function.Function;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.PRIVATE_CONTEXT;

final class RagModel extends AbstractChatModel {
    private final Function<ModelRequest, ModelResponse> reply;
    final List<ModelRequest> requests = new CopyOnWriteArrayList<>();

    RagModel(Function<ModelRequest, ModelResponse> reply) {
        super(new ModelConfig("local", ModelCapabilities.unknown(PRIVATE_CONTEXT), 0.3, 512, null));
        this.reply = reply;
    }

    @Override
    protected ModelResponse doGenerate(ModelRequest request) {
        requests.add(request);
        return reply.apply(request);
    }
}
