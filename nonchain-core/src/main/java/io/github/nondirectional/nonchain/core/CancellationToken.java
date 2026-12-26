package io.github.nondirectional.nonchain.core;

import java.util.concurrent.CancellationException;

/** A read-only signal. The owner controls cancellation, consumers only observe it. */
@FunctionalInterface
public interface CancellationToken {
    CancellationToken NONE = () -> false;

    /** Implementations must be safe to read from any thread. */
    boolean isCancelled();

    default void throwIfCancelled() {
        if (isCancelled()) {
            throw new CancellationException("Operation cancelled");
        }
    }
}
