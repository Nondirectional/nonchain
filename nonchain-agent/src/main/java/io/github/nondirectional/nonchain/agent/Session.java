package io.github.nondirectional.nonchain.agent;

import java.util.List;
import java.util.Objects;

/** An immutable, versioned view of one owner's conversation. */
public record Session(SessionKey key, long version, Transcript transcript) {
    public Session {
        Objects.requireNonNull(key, "key");
        Objects.requireNonNull(transcript, "transcript");
        if (version < 0) {
            throw new IllegalArgumentException("Session version must be nonnegative");
        }
    }

    public static Session empty(SessionKey key) {
        return new Session(key, 0, new Transcript(List.of()));
    }

    @Override
    public String toString() {
        return "Session[version=" + version + "]";
    }
}
