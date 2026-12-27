package io.github.nondirectional.nonchain.rag;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Ordered final matches with optional, separately authorized diagnostic metadata. */
public record RetrievalResponse(List<SearchResult> results, Optional<RetrievalDiagnostics> diagnostics) {
    public RetrievalResponse {
        results = List.copyOf(results);
        Objects.requireNonNull(diagnostics, "diagnostics");
        if (diagnostics.isPresent() && diagnostics.orElseThrow().returnedCount() != results.size()) {
            throw new IllegalArgumentException("Diagnostic count does not match results");
        }
    }

    public RetrievalResponse(List<SearchResult> results) {
        this(results, Optional.empty());
    }

    @Override
    public String toString() {
        return "RetrievalResponse[results=" + results.size() + "]";
    }
}
