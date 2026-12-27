package io.github.nondirectional.nonchain.rag;

import java.util.Objects;

/** Identifies one immutable revision, including the host-authorized scope. */
public record DocumentVersion(KnowledgeScope scope, String documentId, String version) {
    public DocumentVersion {
        Objects.requireNonNull(scope, "scope");
        RagValues.requireText(documentId, "documentId");
        RagValues.requireText(version, "version");
    }

    @Override
    public String toString() {
        return "DocumentVersion[redacted]";
    }
}
