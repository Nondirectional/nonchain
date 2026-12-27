package io.github.nondirectional.nonchain.rag;

import java.io.Serial;
import java.util.concurrent.CancellationException;
import java.util.function.Supplier;

/** The cause of a failed private RAG call. Provider exceptions may contain excerpts and are not retained. */
public final class RagException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public enum Reason {
        RETRIEVAL, GENERATION, EMPTY_ANSWER, INVALID_RESPONSE, TRUNCATED, CONTENT_FILTER, TOOL_CALLS, OTHER_STOP
    }

    private final Reason reason;

    RagException(Reason reason) {
        super("RAG operation failed: " + reason);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    @SuppressWarnings("removal")
    static <T> T call(Reason reason, Supplier<T> action) {
        try {
            return action.get();
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (failure instanceof CancellationException || failure instanceof InterruptedException) {
                throw new CancellationException("RAG call cancelled");
            }
            throw new RagException(reason);
        }
    }
}
