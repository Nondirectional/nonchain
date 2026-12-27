package io.github.nondirectional.nonchain.rag;

import java.util.Objects;

/** The tenant and knowledge base granted by the host. Bind these before accepting any document or query. */
public record KnowledgeScope(String tenantId, String knowledgeBaseId) {
    public KnowledgeScope {
        RagValues.requireText(tenantId, "tenantId");
        RagValues.requireText(knowledgeBaseId, "knowledgeBaseId");
    }

    public void require(DocumentVersion key) {
        if (!equals(Objects.requireNonNull(key, "key").scope())) {
            throw new IllegalArgumentException("Document outside the bound knowledge scope");
        }
    }

    @Override
    public String toString() {
        return "KnowledgeScope[redacted]";
    }
}
