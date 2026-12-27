package io.github.nondirectional.nonchain.rag;

/** A scoped store that can also perform independent ranked searches before client-side fusion. */
public interface RecallBackend extends KnowledgeStore {
    /**
     * Apply scope and query restrictions before ranking and limiting each lane.
     * Return one result per matching reference and lane, in descending rank order.
     */
    Recall recall(SearchQuery query, RetrievalWindows windows);
}
