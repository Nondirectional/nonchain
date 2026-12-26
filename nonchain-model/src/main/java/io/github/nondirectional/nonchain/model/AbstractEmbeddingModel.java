package io.github.nondirectional.nonchain.model;

import io.github.nondirectional.nonchain.core.CancellationToken;

import java.util.List;
import java.util.Objects;

/** Shared validation for remote batches. Providers must also verify any wire indices. */
public abstract class AbstractEmbeddingModel implements EmbeddingModel {
    @Override
    public final List<Embedding> embedAll(List<String> texts, CancellationToken cancellation) {
        Objects.requireNonNull(cancellation, "cancellation").throwIfCancelled();
        var input = List.copyOf(texts);
        if (input.isEmpty() || input.stream().anyMatch(String::isBlank)) {
            throw new IllegalArgumentException("Expected a nonempty batch of nonblank texts");
        }
        var result = List.copyOf(doEmbed(input, cancellation::throwIfCancelled));
        cancellation.throwIfCancelled();
        if (result.size() != input.size()) {
            throw new IllegalStateException("Embedding count does not match the input");
        }
        int dimensions = result.getFirst().dimensions();
        if (result.stream().anyMatch(vector -> vector.dimensions() != dimensions)) {
            throw new IllegalStateException("Inconsistent embedding dimensions");
        }
        return result;
    }

    /** Invoke checkCancellation after encoding and immediately before dispatch. */
    protected abstract List<Embedding> doEmbed(List<String> texts, Runnable checkCancellation);
}
