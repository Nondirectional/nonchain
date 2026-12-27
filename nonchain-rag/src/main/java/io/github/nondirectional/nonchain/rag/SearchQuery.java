package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Query with optional, additional restrictions. An empty ID list adds no condition.
 * A host-authorized store always enforces its own tenant and knowledge base.
 */
public final class SearchQuery {
    private final String text;
    private final Embedding embedding;
    private final List<String> knowledgeBaseIds;
    private final List<String> documentIds;
    private final List<String> chunkIds;
    private final MetadataFilter metadataFilter;

    SearchQuery(String text, Embedding embedding) {
        this(new Builder().text(text), Objects.requireNonNull(embedding, "embedding"));
    }

    private SearchQuery(Builder builder, Embedding embedding) {
        text = builder.text;
        this.embedding = embedding;
        if (text == null && embedding == null) {
            throw new IllegalArgumentException("Provide query text or a vector");
        }
        if (embedding != null) {
            IndexedChunk.requireNonzero(embedding);
        }
        knowledgeBaseIds = builder.knowledgeBaseIds;
        documentIds = builder.documentIds;
        chunkIds = builder.chunkIds;
        metadataFilter = builder.metadataFilter;
    }

    public static Builder builder() {
        return new Builder();
    }

    public RetrievalMode mode() {
        if (!hasText()) {
            return RetrievalMode.KNN;
        }
        return hasVector() ? RetrievalMode.HYBRID : RetrievalMode.BM25;
    }

    public boolean hasText() { return text != null; }
    public boolean hasVector() { return embedding != null; }
    public String text() { return text; }
    public float[] vector() { return embedding == null ? null : embedding.toArray(); }
    public List<String> knowledgeBaseIds() { return knowledgeBaseIds; }
    public List<String> documentIds() { return documentIds; }
    public List<String> chunkIds() { return chunkIds; }
    public MetadataFilter metadataFilter() { return metadataFilter; }

    Embedding embedding() {
        return embedding;
    }

    /** Whether the additional knowledge base restriction includes this view. */
    public boolean includes(KnowledgeScope scope) {
        return knowledgeBaseIds.isEmpty() || knowledgeBaseIds.contains(scope.knowledgeBaseId());
    }

    /** Checks the query predicates only. The backend must also check its bound scope. */
    public boolean matches(ChunkRef ref, IndexEntry entry) {
        return includes(ref.scope())
                && (documentIds.isEmpty() || documentIds.contains(ref.documentId()))
                && (metadataFilter == null || metadataFilter.test(entry.metadata()))
                && (chunkIds.isEmpty() || chunkIds.contains(ref.id()));
    }

    List<String> appliedFilters() {
        var labels = new ArrayList<String>();
        labels.add("scope");
        if (!knowledgeBaseIds.isEmpty()) {
            labels.add("knowledgeBaseIds");
        }
        if (!documentIds.isEmpty()) {
            labels.add("documentIds");
        }
        if (!chunkIds.isEmpty()) {
            labels.add("chunkIds");
        }
        if (metadataFilter != null) {
            labels.add("metadata");
        }
        return List.copyOf(labels);
    }

    @Override
    public String toString() {
        return "SearchQuery[redacted]";
    }

    public static final class Builder {
        private String text;
        private Embedding embedding;
        private List<String> knowledgeBaseIds = List.of();
        private List<String> documentIds = List.of();
        private List<String> chunkIds = List.of();
        private MetadataFilter metadataFilter;

        private Builder() {}

        public Builder text(String text) {
            if (text != null) {
                RagValues.requireUnicode(text);
            }
            this.text = text == null || text.isBlank() ? null : text.strip();
            return this;
        }

        public Builder vector(float... values) {
            embedding = values == null ? null : Embedding.of(values);
            return this;
        }

        public Builder knowledgeBaseIds(List<String> ids) {
            knowledgeBaseIds = snapshot(ids);
            return this;
        }

        public Builder documentIds(List<String> ids) {
            documentIds = snapshot(ids);
            return this;
        }

        /** Values are produced by {@link ChunkRef#id()}. */
        public Builder chunkIds(List<String> ids) {
            chunkIds = snapshot(ids);
            return this;
        }

        public Builder metadataFilter(MetadataFilter filter) {
            metadataFilter = filter;
            return this;
        }

        private static List<String> snapshot(List<String> input) {
            var copy = new ArrayList<String>();
            if (input != null) {
                for (var id : input) {
                    if (id == null) {
                        throw new IllegalArgumentException("Missing query ID");
                    }
                    RagValues.requireText(id, "query ID");
                    copy.add(id);
                }
            }
            return List.copyOf(copy);
        }

        public SearchQuery build() {
            return new SearchQuery(this, embedding);
        }
    }
}
