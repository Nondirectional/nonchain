package io.github.nondirectional.nonchain.rag;

import java.util.Objects;

/** One ranked source. Only the numeric score may change during fusion and reranking. */
public record SearchResult(ChunkRef ref, IndexEntry entry, double score) {
    public SearchResult {
        Objects.requireNonNull(ref, "ref");
        Objects.requireNonNull(entry, "entry");
        if (!Double.isFinite(score)) {
            throw new IllegalArgumentException("Expected a finite score");
        }
    }

    SearchResult withScore(double value) {
        return new SearchResult(ref, entry, value);
    }

    @Override
    public String toString() {
        return "SearchResult[ref=" + ref + "]";
    }
}
