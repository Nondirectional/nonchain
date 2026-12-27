package io.github.nondirectional.nonchain.rag;

import java.util.Objects;

/** Positions before and after a single, fully qualified citation. */
public record ContextExpansionRequest(ChunkRef center, int before, int after, boolean includeCenter) {
    public ContextExpansionRequest {
        Objects.requireNonNull(center, "center");
        if (before < 0 || after < 0 || !includeCenter && before == 0 && after == 0) {
            throw new IllegalArgumentException("Invalid context window");
        }
    }

    public ContextExpansionRequest(ChunkRef center) {
        this(center, 0, 0);
    }

    public ContextExpansionRequest(ChunkRef center, int before, int after) {
        this(center, before, after, true);
    }
}
