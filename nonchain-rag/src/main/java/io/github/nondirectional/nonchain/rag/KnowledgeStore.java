package io.github.nondirectional.nonchain.rag;

import java.util.Optional;

/**
 * Storage bound to one immutable, host-authorized scope. Implementations must reject
 * keys outside that scope and publish each document in one atomic operation.
 */
public interface KnowledgeStore {
    KnowledgeScope scope();

    /** Returns the whole committed revision or empty if it is not yet published. */
    Optional<IndexedDocument> find(DocumentVersion key);

    /**
     * Inserts if absent. Returns the committed winner for this key, even if another
     * writer supplied different content. Callers must compare with the intended input.
     * A failed call may have committed if the acknowledgement was lost. Retry with
     * the same version and input. No partial version may be visible.
     */
    IndexedDocument putIfAbsent(IndexedDocument document);
}
