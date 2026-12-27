package io.github.nondirectional.nonchain.rag;

import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * Weighted client-side fusion. RRF uses one-based ranks and a constant of 60.
 * Linear fusion normalizes each lane to [0, 1], with 1 for a constant lane.
 * Ties preserve encounter order, keyword lane first.
 */
public record Fusion(FusionStrategy strategy, double vectorWeight, double keywordWeight) {
    public Fusion {
        Objects.requireNonNull(strategy, "strategy");
        if (vectorWeight <= 0 || keywordWeight <= 0 || !Double.isFinite(vectorWeight + keywordWeight)) {
            throw new IllegalArgumentException("Weights must be positive with a finite sum");
        }
    }

    public static Fusion defaults() {
        return new Fusion(FusionStrategy.RRF, 1, 1);
    }

    /** Each lane must be in rank order and contain at most one result per citation. */
    public List<SearchResult> fuse(List<SearchResult> vectors, List<SearchResult> keywords) {
        return fuse(new Recall(vectors, keywords));
    }

    List<SearchResult> fuse(Recall recall) {
        var merged = new LinkedHashMap<ChunkRef, SearchResult>();
        accumulate(merged, recall.keywords(), keywordWeight);
        accumulate(merged, recall.vectors(), vectorWeight);
        return merged.values().stream().sorted(Comparator.comparingDouble(SearchResult::score).reversed()).toList();
    }

    private void accumulate(Map<ChunkRef, SearchResult> merged, List<SearchResult> lane, double weight) {
        double min = Double.POSITIVE_INFINITY;
        double max = Double.NEGATIVE_INFINITY;
        if (strategy == FusionStrategy.LINEAR) {
            for (var hit : lane) {
                min = Math.min(min, hit.score());
                max = Math.max(max, hit.score());
            }
        }
        for (int i = 0; i < lane.size(); i++) {
            var hit = lane.get(i);
            var previous = merged.get(hit.ref());
            double score = switch (strategy) {
                case RRF -> weight / (61.0 + i);
                case LINEAR -> weight * normalize(hit.score(), min, max);
            };
            merged.put(hit.ref(), hit.withScore(previous == null ? score : previous.score() + score));
        }
    }

    private static double normalize(double score, double min, double max) {
        if (min == max) {
            return 1;
        }
        if (Double.isInfinite(max - min)) {
            return (score / 2 - min / 2) / (max / 2 - min / 2);
        }
        return (score - min) / (max - min);
    }
}
