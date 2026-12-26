package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ConcurrentHashMap;

/** Process-local history. The host controls its lifetime. Clearing a session retains its version. */
public final class InMemorySessionStore implements SessionStore {
    private final ConcurrentHashMap<SessionKey, Session> sessions = new ConcurrentHashMap<>();

    @Override
    public Session load(SessionKey key) {
        var current = sessions.get(Objects.requireNonNull(key, "session key"));
        return current == null ? Session.empty(key) : current;
    }

    @Override
    public long append(SessionKey key, long expectedVersion, List<Message> entries) {
        var batch = new Transcript(entries);
        if (batch.entries().isEmpty()) {
            throw new IllegalArgumentException("Empty session batch");
        }
        return update(key, expectedVersion, batch);
    }

    /** Erase this key's history and advance its version, invalidating even a previously empty snapshot. */
    public long clear(SessionKey key, long expectedVersion) {
        return update(key, expectedVersion, new Transcript(List.of()));
    }

    private long update(SessionKey key, long expectedVersion, Transcript batch) {
        Objects.requireNonNull(key, "session key");
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("Session version must be nonnegative");
        }
        return sessions.compute(key, (owner, current) -> {
            long version = current == null ? 0 : current.version();
            if (version != expectedVersion) {
                throw new SessionConflictException();
            }
            long next = Math.incrementExact(version);
            if (current == null || batch.entries().isEmpty()) {
                return new Session(owner, next, batch);
            }
            var combined = new ArrayList<>(current.transcript().entries());
            combined.addAll(batch.entries());
            return new Session(owner, next, new Transcript(combined));
        }).version();
    }
}
