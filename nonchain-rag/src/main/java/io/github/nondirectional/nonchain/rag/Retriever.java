package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.EmbeddingModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Scoped recall followed by client-side fusion, optional reranking and final truncation. */
public final class Retriever {
    private final KnowledgeScope scope;
    private final RecallBackend backend;
    private final EmbeddingModel embeddings;

    Retriever(KnowledgeScope scope, RecallBackend backend, EmbeddingModel embeddings) {
        this.scope = scope;
        this.backend = backend;
        this.embeddings = embeddings;
    }

    public RetrievalResponse retrieve(String question) {
        return retrieve(question, RetrievalOptions.builder().build());
    }

    /** Embeds the text once and requests both vector and keyword results. */
    public RetrievalResponse retrieve(String question, RetrievalOptions options) {
        Objects.requireNonNull(options, "options");
        RagValues.requireText(question, "question");
        requireScope();
        long start = System.nanoTime();
        String text = question.strip();
        var query = new SearchQuery(text, embeddings.embed(text));
        return search(query, options, start);
    }

    private void requireScope() {
        if (!scope.equals(backend.scope())) {
            throw new IllegalStateException("Storage scope changed");
        }
    }

    private RetrievalResponse search(SearchQuery query, RetrievalOptions options, long start) {
        requireScope();
        var windows = options.windows();
        var raw = backend.recall(query, windows);
        requireScope();
        checkScope(raw.vectors());
        checkScope(raw.keywords());
        var recall = raw.limit(windows);
        var vectors = recall.vectors();
        var keywords = recall.keywords();
        var fused = options.fusion().fuse(recall);
        var candidates = first(fused, windows.candidateCount());
        var ranked = options.reranker().map(r -> r.rerank(query.text(), candidates)).orElse(candidates);
        var results = first(ranked, windows.topK());

        var matched = new ArrayList<String>();
        if (!vectors.isEmpty()) {
            matched.add("vector");
        }
        if (!keywords.isEmpty()) {
            matched.add("keyword");
        }
        long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        var data = new RetrievalDiagnostics(windows, RetrievalDiagnostics.FusionLocation.CLIENT,
                vectors.size(), keywords.size(), candidates.size(), results.size(), tookMs,
                List.of("scope"), matched);
        return options.finish(results, data);
    }

    private void checkScope(List<SearchResult> hits) {
        for (var hit : hits) {
            scope.require(hit.ref().document());
        }
    }

    private static List<SearchResult> first(List<SearchResult> hits, int limit) {
        return hits.subList(0, Math.min(limit, hits.size()));
    }
}
