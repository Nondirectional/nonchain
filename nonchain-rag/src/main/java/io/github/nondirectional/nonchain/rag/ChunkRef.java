package io.github.nondirectional.nonchain.rag;

import java.util.Objects;

/** A stable citation, with the zero-based position in the original ordered input. */
public record ChunkRef(DocumentVersion document, int chunkIndex) {
    public ChunkRef {
        Objects.requireNonNull(document, "document");
        if (chunkIndex < 0) {
            throw new IllegalArgumentException("Negative chunk index");
        }
    }

    /** A stable filter value. Possessing an ID never grants access to a scope. */
    public String id() {
        return document.id() + "." + chunkIndex;
    }

    public KnowledgeScope scope() {
        return document.scope();
    }

    public String documentId() {
        return document.documentId();
    }

    public String version() {
        return document.version();
    }

    @Override
    public String toString() {
        return "ChunkRef[chunkIndex=" + chunkIndex + "]";
    }
}
