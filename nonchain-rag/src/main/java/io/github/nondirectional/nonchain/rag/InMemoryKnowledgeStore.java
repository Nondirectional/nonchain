package io.github.nondirectional.nonchain.rag;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;

/** An in-process store. All writers for one scope use a single short publication lock. */
public final class InMemoryKnowledgeStore implements RecallBackend {
    /**
     * Host-side factory. Only pass the selected view to an application that must not
     * be able to change its own scope.
     */
    public static final class Database {
        private final Map<KnowledgeScope, InMemoryKnowledgeStore> views = new ConcurrentHashMap<>();

        public InMemoryKnowledgeStore open(KnowledgeScope scope) {
            return views.computeIfAbsent(scope, InMemoryKnowledgeStore::new);
        }
    }

    private final KnowledgeScope scope;
    private final Map<DocumentVersion, IndexedDocument> documents = new LinkedHashMap<>();
    private int dimensions;

    /** Creates a standalone store. Use {@link Database#open} to share data across requests. */
    public InMemoryKnowledgeStore(KnowledgeScope scope) {
        this.scope = Objects.requireNonNull(scope, "scope");
    }

    @Override
    public KnowledgeScope scope() {
        return scope;
    }

    @Override
    public synchronized Optional<IndexedDocument> find(DocumentVersion key) {
        scope.require(key);
        return Optional.ofNullable(documents.get(key));
    }

    @Override
    public synchronized IndexedDocument putIfAbsent(IndexedDocument document) {
        scope.require(document.key());
        var existing = documents.get(document.key());
        if (existing != null) {
            return existing;
        }
        if (dimensions != 0 && dimensions != document.dimensions()) {
            throw new IllegalArgumentException("Incompatible vector dimensions for this knowledge base");
        }
        documents.put(document.key(), document);
        dimensions = document.dimensions();
        return document;
    }

    @Override
    public Recall recall(SearchQuery query, RetrievalWindows windows) {
        Objects.requireNonNull(windows, "windows");
        if (!query.includes(scope)) {
            return new Recall(List.of(), List.of());
        }
        List<IndexedDocument> snapshot;
        synchronized (this) {
            if (query.hasVector() && dimensions != 0 && query.embedding().dimensions() != dimensions) {
                throw new IllegalArgumentException("Query and index have different vector dimensions");
            }
            snapshot = List.copyOf(documents.values());
        }
        return InMemoryRecall.rank(snapshot, query, windows);
    }
}
