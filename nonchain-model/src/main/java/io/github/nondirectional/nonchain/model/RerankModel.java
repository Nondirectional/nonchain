package io.github.nondirectional.nonchain.model;

import java.util.List;

/** Scores candidate text in a batch. Mapping indices back to source documents belongs to the caller. */
@FunctionalInterface
public interface RerankModel {
    /** A nonpositive limit requests all candidates. Scores are returned in the service's order. */
    List<Score> score(String query, List<String> documents, int topN);

    /** Index is supplied by the provider. Check it against the original batch before use. */
    record Score(int index, double relevance) {
        public Score {
            if (!Double.isFinite(relevance)) {
                throw new IllegalArgumentException("Relevance must be finite");
            }
        }
    }
}
