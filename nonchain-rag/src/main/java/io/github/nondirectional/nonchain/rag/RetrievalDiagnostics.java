package io.github.nondirectional.nonchain.rag;

import java.util.List;
import java.util.Objects;

/**
 * Metadata only. Names identify fixed filter kinds and lanes, never user data,
 * field values, raw queries, citations, embeddings or document bodies.
 */
public record RetrievalDiagnostics(RetrievalWindows windows, FusionLocation fusionLocation,
                                   int vectorHits, int keywordHits, int candidateCount, int returnedCount,
                                   long tookMs, List<String> filtersApplied, List<String> matchedRetrievers) {
    public enum FusionLocation { CLIENT, NONE }

    public RetrievalDiagnostics {
        Objects.requireNonNull(windows, "windows");
        Objects.requireNonNull(fusionLocation, "fusionLocation");
        if (vectorHits < 0 || vectorHits > windows.vectorWindow()
                || keywordHits < 0 || keywordHits > windows.keywordWindow()
                || candidateCount < 0 || candidateCount > windows.candidateCount()
                || candidateCount > (long) vectorHits + keywordHits
                || returnedCount < 0 || returnedCount > candidateCount || returnedCount > windows.topK()
                || tookMs < 0) {
            throw new IllegalArgumentException("Invalid retrieval counts or elapsed time");
        }
        filtersApplied = names(filtersApplied);
        matchedRetrievers = names(matchedRetrievers);
    }

    private static List<String> names(List<String> input) {
        var snapshot = List.copyOf(input);
        for (String name : snapshot) {
            RagValues.requireText(name, "diagnostic label");
        }
        return snapshot;
    }

    @Override
    public String toString() {
        return "RetrievalDiagnostics[vectorHits=" + vectorHits + ", keywordHits=" + keywordHits
                + ", candidates=" + candidateCount + ", returned=" + returnedCount + ", tookMs=" + tookMs + "]";
    }
}
