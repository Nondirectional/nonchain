package io.github.nondirectional.nonchain.rag;

import java.util.List;
import java.util.Objects;

/** The smallest publishable unit. Readers can only see a complete, ordered revision. */
public record IndexedDocument(DocumentVersion key, List<IndexedChunk> chunks) {
    public IndexedDocument {
        Objects.requireNonNull(key, "key");
        chunks = List.copyOf(chunks);
        if (chunks.isEmpty()) {
            throw new IllegalArgumentException("Empty document");
        }
        int dimensions = chunks.getFirst().dimensions();
        for (int i = 0; i < chunks.size(); i++) {
            var chunk = chunks.get(i);
            if (!key.equals(chunk.ref().document()) || i != chunk.ref().chunkIndex()) {
                throw new IllegalArgumentException("Invalid source or chunk sequence");
            }
            if (chunk.dimensions() != dimensions) {
                throw new IllegalArgumentException("Inconsistent vector dimensions");
            }
        }
    }

    public int dimensions() {
        return chunks.getFirst().dimensions();
    }

    @Override
    public String toString() {
        return "IndexedDocument[chunks=" + chunks.size() + ", dimensions=" + dimensions() + "]";
    }
}
