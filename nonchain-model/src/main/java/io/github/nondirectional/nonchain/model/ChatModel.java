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

    /** Generate one complete answer conforming to the given record class. No retry or text fallback. */
    default <T> T generate(String input, Class<T> type) {
        return generate(ModelRequest.user(input), type);
    }

    /** Retain the caller's per-request settings. A conflicting explicit schema is never replaced. */
    default <T> T generate(ModelRequest request, Class<T> type) {
        request.throwIfCancelled();
        capabilities().require(ModelCapabilities.Feature.STRUCTURED_OUTPUT);
        var output = StructuredOutput.of(type);
        if (request.outputSchema() != null && !request.outputSchema().equals(output.schema())) {
            throw new IllegalArgumentException("Request schema does not match the output type");
        }
        var typed = request.toBuilder().outputSchema(output.schema()).build();
        typed.throwIfCancelled();
        var response = generate(typed);
        typed.throwIfCancelled();
        return output.parse(response);
    }

    /** Delivers ordered deltas on the calling thread, returning the complete response on success. */
    ModelResponse stream(ModelRequest request, Consumer<ModelDelta> listener);

    /** A convenience for a complete text answer. Use generate to inspect other stop reasons. */
    default String chat(String input) {
        return generate(ModelRequest.user(input)).requireText();
    }
}
