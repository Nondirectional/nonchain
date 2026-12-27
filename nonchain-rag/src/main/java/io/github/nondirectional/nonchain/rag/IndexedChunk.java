package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;

import java.util.Objects;

/** A position, its original content and a nonzero embedding suitable for cosine similarity. */
public record IndexedChunk(ChunkRef ref, IndexEntry entry, Embedding embedding) {
    public IndexedChunk {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(entry, "entry");
        requireNonzero(Objects.requireNonNull(embedding, "embedding"));
    }

    static void requireNonzero(Embedding vector) {
        for (int i = 0; i < vector.dimensions(); i++) {
            if (vector.value(i) != 0) {
                return;
            }
        }
        throw new IllegalArgumentException("Zero vector has no direction");
    }

    /** Reconstitutes a stored vector without exposing a provider-specific type to storage adapters. */
    public static IndexedChunk fromVector(ChunkRef ref, IndexEntry entry, float[] vector) {
        return new IndexedChunk(ref, entry, Embedding.of(vector));
    }

    public int dimensions() {
        return embedding.dimensions();
    }

    public float[] vector() {
        return embedding.toArray();
    }

    @Override
    public String toString() {
        return "IndexedChunk[ref=" + ref + ", dimensions=" + dimensions() + "]";
    }
}
