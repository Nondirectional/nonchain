package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.model.EmbeddingModel;

/** Offline example using a host-supplied model and no provider SDK. */
public final class ModelOnly {
    public static void main(String[] args) {
        EmbeddingModel model = (texts, cancellation) -> {
            cancellation.throwIfCancelled();
            return texts.stream().map(text -> Embedding.of(
                    text.codePointCount(0, text.length()),
                    text.codePoints().filter(Character::isDigit).count()
            )).toList();
        };

        var vector = model.embed("Java 21");
        if (!vector.equals(Embedding.of(7, 2))) {
            throw new IllegalStateException("Unexpected embedding");
        }
        System.out.println("Model-only: " + vector.dimensions() + " dimensions");
    }
}
