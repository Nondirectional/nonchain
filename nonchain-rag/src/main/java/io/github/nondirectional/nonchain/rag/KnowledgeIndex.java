package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.EmbeddingModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Embeds ordered entries in batches and publishes one complete immutable version at a time. */
public final class KnowledgeIndex {
    private final KnowledgeStore store;
    private final KnowledgeScope scope;
    private final EmbeddingModel embeddings;
    private final int batchSize;

    private KnowledgeIndex(Builder builder) {
        store = Objects.requireNonNull(builder.store, "store");
        scope = Objects.requireNonNull(store.scope(), "scope");
        embeddings = Objects.requireNonNull(builder.embeddings, "embeddings");
        batchSize = builder.batchSize;
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Creates a retriever using this index's model and bound storage view. */
    public Retriever retriever() {
        if (store instanceof RecallBackend backend) {
            return new Retriever(scope, backend, embeddings);
        }
        throw new UnsupportedOperationException("This knowledge store does not support recall");
    }

    /** Indexes plain paragraphs in order. Use {@link #upsertEntries} for additional source attributes. */
    public List<ChunkRef> upsert(String documentId, String version, List<String> paragraphs) {
        var entries = new ArrayList<IndexEntry>();
        for (String paragraph : paragraphs) {
            entries.add(new IndexEntry(paragraph));
        }
        return upsertEntries(documentId, version, entries);
    }

    /**
     * Returns the stable references in source order. An empty input creates no version.
     * Repeating a committed version with the same source skips embedding. Concurrent
     * calls may compute embeddings independently but publish only one whole result.
     *
     * @throws VersionConflictException if this version already has different entries
     */
    public List<ChunkRef> upsertEntries(String documentId, String version, List<IndexEntry> entries) {
        var key = new DocumentVersion(scope, documentId, version);
        var input = List.copyOf(entries);
        var existing = store.find(key);
        if (existing.isPresent()) {
            return references(key, input, existing.orElseThrow());
        }
        if (input.isEmpty()) {
            return List.of();
        }
        var document = embed(key, input);
        return references(key, input, store.putIfAbsent(document));
    }

    private IndexedDocument embed(DocumentVersion key, List<IndexEntry> input) {
        var result = new ArrayList<IndexedChunk>(input.size());
        for (int start = 0; start < input.size();) {
            int end = start + Math.min(batchSize, input.size() - start);
            var texts = input.subList(start, end).stream().map(IndexEntry::text).toList();
            var response = embeddings.embedAll(texts);
            if (response == null || response.size() != texts.size()) {
                throw new IllegalStateException("Expected one embedding per input");
            }
            for (int i = start; i < end; i++) {
                var vector = response.get(i - start);
                if (vector == null || !result.isEmpty() && vector.dimensions() != result.getFirst().dimensions()) {
                    throw new IllegalStateException("Missing embedding or inconsistent dimensions");
                }
                try {
                    result.add(new IndexedChunk(new ChunkRef(key, i), input.get(i), vector));
                } catch (IllegalArgumentException e) {
                    throw new IllegalStateException("Invalid embedding", e);
                }
            }
            start = end;
        }
        return new IndexedDocument(key, result);
    }

    private static List<ChunkRef> references(DocumentVersion key, List<IndexEntry> input, IndexedDocument saved) {
        if (saved == null || !key.equals(saved.key())) {
            throw new IllegalStateException("Storage returned the wrong document version");
        }
        if (saved.chunks().size() != input.size()) {
            throw new VersionConflictException();
        }
        for (int i = 0; i < input.size(); i++) {
            if (!saved.chunks().get(i).entry().equals(input.get(i))) {
                throw new VersionConflictException();
            }
        }
        return saved.chunks().stream().map(IndexedChunk::ref).toList();
    }

    public static final class Builder {
        private KnowledgeStore store;
        private EmbeddingModel embeddings;
        private int batchSize = 32;

        private Builder() {}

        public Builder store(KnowledgeStore store) {
            this.store = store;
            return this;
        }

        public Builder embeddings(EmbeddingModel embeddings) {
            this.embeddings = embeddings;
            return this;
        }

        /** Maximum number of texts in one model call. Defaults to 32. */
        public Builder batchSize(int size) {
            if (size < 1) {
                throw new IllegalArgumentException("Batch size must be positive");
            }
            batchSize = size;
            return this;
        }

        public KnowledgeIndex build() {
            return new KnowledgeIndex(this);
        }
    }
}
