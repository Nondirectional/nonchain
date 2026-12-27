package io.github.nondirectional.nonchain.model;

/**
 * A trusted, concurrency-safe estimator for one complete model input. Count the normalized
 * messages, visible tools and protocol overhead, including any differences for streaming.
 * Use the immutable config bound to the prepared request for model-specific encoding.
 * The model identifies the adapter. Reading its live config could select a different model.
 * The request can carry private data. Do not retain it or log its contents.
 */
@FunctionalInterface
public interface RequestTokenEstimator {
    /** Return a nonnegative count. Throw if this model or any input part cannot be measured. */
    long estimate(ChatModel model, ModelConfig config, ModelRequest prepared, boolean streaming);
}
