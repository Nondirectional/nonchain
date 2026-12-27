package io.github.nondirectional.nonchain.rag;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

/**
 * A complete reply and the ordered passages supplied to the model, or an explicit absence of matches.
 * Sources identify the context of the answer. They do not certify the model's claims.
 */
public record RagAnswer(Status status, String text, List<ChunkRef> sources) {
    public enum Status { ANSWERED, NO_MATCH }

    public RagAnswer {
        Objects.requireNonNull(status, "status");
        Objects.requireNonNull(text, "text");
        sources = List.copyOf(sources);
        if (status == Status.NO_MATCH) {
            if (!text.isEmpty() || !sources.isEmpty()) {
                throw new IllegalArgumentException("No-match results cannot include an answer or sources");
            }
        } else {
            RagValues.requireText(text, "answer");
            if (sources.isEmpty() || new HashSet<>(sources).size() != sources.size()) {
                throw new IllegalArgumentException("Expected distinct sources for an answer");
            }
            for (var ref : sources) {
                if (!sources.getFirst().scope().equals(ref.scope())) {
                    throw new IllegalArgumentException("Sources must belong to one authorized scope");
                }
            }
        }
    }

    @Override
    public String toString() {
        return "RagAnswer[status=" + status + ", sources=" + sources.size() + "]";
    }
}
