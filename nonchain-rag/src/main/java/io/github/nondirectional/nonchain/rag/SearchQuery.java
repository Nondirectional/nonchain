package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;

import java.util.Objects;

/** Immutable, normalized query passed to a scope-bound backend. */
public final class SearchQuery {
    private final String text;
    private final Embedding embedding;

    SearchQuery(String text, Embedding embedding) {
        RagValues.requireText(text, "query");
        this.text = text.strip();
        this.embedding = Objects.requireNonNull(embedding, "embedding");
        IndexedChunk.requireNonzero(embedding);
    }

    public String text() {
        return text;
    }

    /** Returns a fresh copy so storage adapters can use primitive arrays. */
    public float[] vector() {
        return embedding.toArray();
    }

    Embedding embedding() {
        return embedding;
    }

    @Override
    public String toString() {
        return "SearchQuery[redacted]";
    }
}
