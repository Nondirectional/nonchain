package io.github.nondirectional.nonchain.agent;

/** A different writer advanced this session. No entries from the rejected batch were committed. */
public final class SessionConflictException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public SessionConflictException() {
        super("Session version changed");
    }
}
