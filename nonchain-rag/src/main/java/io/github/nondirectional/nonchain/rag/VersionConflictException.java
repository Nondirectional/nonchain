package io.github.nondirectional.nonchain.rag;

import java.io.Serial;

/** The same version already exists with different source text, order or attributes. */
public final class VersionConflictException extends IllegalStateException {
    @Serial
    private static final long serialVersionUID = 1L;

    public VersionConflictException() {
        super("Document version already has different content. Use a new version.");
    }
}
