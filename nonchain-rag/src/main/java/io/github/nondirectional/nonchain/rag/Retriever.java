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

    /** Uses exactly the supplied text and/or vector, without invoking the embedding model. */
    public RetrievalResponse search(SearchQuery query) {
        return search(query, RetrievalOptions.builder().build());
    }

    public RetrievalResponse search(SearchQuery query, RetrievalOptions options) {
        return search(Objects.requireNonNull(query, "query"), Objects.requireNonNull(options, "options"),
                System.nanoTime());
    }

    void requireScope() {
        if (!scope.equals(backend.scope())) {
            throw new IllegalStateException("Storage scope changed");
        }
    }

    private RetrievalResponse search(SearchQuery query, RetrievalOptions options, long start) {
        requireScope();
        var windows = options.windows();
        if (!query.hasText() && options.reranker().isPresent()) {
            throw new IllegalArgumentException("Reranking requires a text query");
        }
        var raw = query.includes(scope) ? backend.recall(query, windows) : new Recall(List.of(), List.of());
        requireScope();
        if (!query.hasText() && !raw.keywords().isEmpty() || !query.hasVector() && !raw.vectors().isEmpty()) {
            throw new IllegalStateException("Unexpected recall lane");
        }
        checkSources(raw.vectors(), query);
        checkSources(raw.keywords(), query);
        var recall = raw.limit(windows);
        var vectors = recall.vectors();
        var keywords = recall.keywords();
        var fused = switch (query.mode()) {
            case HYBRID -> options.fusion().fuse(recall);
            case KNN -> vectors;
            case BM25 -> keywords;
        };
        var candidates = first(fused, windows.candidateCount());
        var ranked = options.reranker().map(r -> r.rerank(query.text(), candidates)).orElse(candidates);
        // An external scoring call may outlive the original view, even when it returns no candidates.
        requireScope();
        var results = first(ranked, windows.topK());

        var matched = new ArrayList<String>();
        if (!vectors.isEmpty()) {
            matched.add("vector");
        }
        if (!keywords.isEmpty()) {
            matched.add("keyword");
        }
        long tookMs = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - start);
        var location = query.mode() == RetrievalMode.HYBRID
                ? RetrievalDiagnostics.FusionLocation.CLIENT : RetrievalDiagnostics.FusionLocation.NONE;
        var data = new RetrievalDiagnostics(windows, location, vectors.size(), keywords.size(), candidates.size(),
                results.size(), tookMs, query.appliedFilters(), matched);
        return options.finish(results, data);
    }

    private void checkSources(List<SearchResult> hits, SearchQuery query) {
        for (var hit : hits) {
            scope.require(hit.ref().document());
            if (!query.matches(hit.ref(), hit.entry())) {
                throw new IllegalStateException("Storage returned a source outside the query restrictions");
            }
        }
    }

    private static List<SearchResult> first(List<SearchResult> hits, int limit) {
        return hits.subList(0, Math.min(limit, hits.size()));
    }
}
