package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;

import java.util.List;

/**
 * A host-owned, concurrency-safe store. Match all components of the supplied key.
 * Never expose another owner's history on a miss.
 */
public interface SessionStore {
    /** Return an immutable snapshot for this key, or Session.empty(key) if it has never existed. */
    Session load(SessionKey key);

    /**
     * Atomically append a nonempty batch of complete interactions and return exactly expectedVersion + 1.
     * Return only after the write has committed. On an uncertain outcome, throw a different exception
     * from SessionConflictException. A caller cannot assume such a write was rolled back.
     * @throws SessionConflictException if the expected version is stale
     */
    long append(SessionKey key, long expectedVersion, List<Message> entries);
}
