package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.RerankModel;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/** Maps a scoring service's batch indices back to the exact original sources, in service order. */
public final class Reranker {
    private final RerankModel model;

    private Reranker(RerankModel model) {
        this.model = Objects.requireNonNull(model, "model");
    }

    public static Reranker of(RerankModel model) {
        return new Reranker(model);
    }

    /** The first valid occurrence of each index wins. Missing candidates are not synthesized. */
    public List<SearchResult> rerank(String query, List<SearchResult> candidates) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("A text query is required for reranking");
        }
        RagValues.requireUnicode(query);
        var batch = candidates == null ? List.<SearchResult>of() : List.copyOf(candidates);
        if (batch.isEmpty()) {
            return List.of();
        }
        var refs = new HashSet<ChunkRef>();
        for (var hit : batch) {
            if (!hit.ref().scope().equals(batch.getFirst().ref().scope()) || !refs.add(hit.ref())) {
                throw new IllegalArgumentException("Expected distinct sources in a single scope");
            }
        }
        var documents = batch.stream().map(hit -> hit.entry().text()).toList();
        var scores = model.score(query, documents, documents.size());
        if (scores == null) {
            throw new IllegalStateException("Missing rerank response");
        }
        var seen = new boolean[batch.size()];
        var result = new ArrayList<SearchResult>();
        for (var score : scores) {
            if (score == null) {
                throw new IllegalStateException("Missing rerank score");
            }
            int i = score.index();
            if (i >= 0 && i < batch.size() && !seen[i]) {
                result.add(batch.get(i).withScore(score.relevance()));
                seen[i] = true;
            }
        }
        return List.copyOf(result);
    }
}
