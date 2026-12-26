package io.github.nondirectional.nonchain.model;

import io.github.nondirectional.nonchain.core.CancellationToken;

import java.util.List;
import java.util.Objects;

/** Produces one vector per text, in input order, with the same dimensions across the batch. */
@FunctionalInterface
public interface EmbeddingModel {
    /**
     * Providers check cancellation immediately before dispatch and must reject
     * missing, duplicate or invalid response indices before returning the batch.
     */
    List<Embedding> embedAll(List<String> texts, CancellationToken cancellation);

    default List<Embedding> embedAll(List<String> texts) {
        return embedAll(texts, CancellationToken.NONE);
    }

    default Embedding embed(String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("Text must not be blank");
        }
        var result = embedAll(List.of(text));
        if (result.size() != 1) {
            throw new IllegalStateException("Expected one embedding");
        }
        return Objects.requireNonNull(result.getFirst(), "Missing embedding");
    }
}
