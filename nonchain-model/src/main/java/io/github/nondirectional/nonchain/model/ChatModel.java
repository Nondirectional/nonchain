package io.github.nondirectional.nonchain.model;

import java.util.function.Consumer;

/**
 * A shareable model. Implementations must keep request overrides local to one call.
 * Extend {@link AbstractChatModel} to share validation between the two dispatch modes.
 */
public interface ChatModel {
    ModelConfig config();

    default ModelCapabilities capabilities() {
        return config().capabilities();
    }

    /** The exact model-visible input, including defaults and any role normalization. No I/O. */
    default ModelRequest prepare(ModelRequest request) {
        return request.resolve(config());
    }

    ModelResponse generate(ModelRequest request);

    /** Delivers ordered deltas on the calling thread, returning the complete response on success. */
    ModelResponse stream(ModelRequest request, Consumer<ModelDelta> listener);

    /** A convenience for a complete text answer. Use generate to inspect other stop reasons. */
    default String chat(String input) {
        return generate(ModelRequest.user(input)).requireText();
    }
}
