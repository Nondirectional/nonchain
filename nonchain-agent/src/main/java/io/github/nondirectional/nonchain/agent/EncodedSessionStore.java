package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Adapter for stores that persist one complete, versioned JSON document per append. */
public abstract class EncodedSessionStore implements SessionStore {
    @Override
    public final long append(SessionKey key, long expectedVersion, List<Message> entries) {
        Objects.requireNonNull(key, "session key");
        if (expectedVersion < 0) {
            throw new IllegalArgumentException("Session version must be nonnegative");
        }
        var batch = new Transcript(entries);
        if (batch.entries().isEmpty()) {
            throw new IllegalArgumentException("Empty session batch");
        }
        return appendBatch(key, expectedVersion, TranscriptCodec.encode(batch));
    }

    /** Compare the version and commit this nonempty batch atomically, as required by {@link SessionStore}. */
    protected abstract long appendBatch(SessionKey key, long expectedVersion, String batch);

    /** Supply all batches since the last clear in ascending, gap-free version order. */
    protected static Session snapshot(SessionKey key, long version, List<String> batches) {
        if (version < batches.size()) {
            throw new IllegalArgumentException("Invalid session version");
        }
        var messages = new ArrayList<Message>();
        for (var json : batches) {
            var batch = TranscriptCodec.decode(json);
            if (batch.entries().isEmpty()) {
                throw new IllegalArgumentException("Empty session batch");
            }
            messages.addAll(batch.entries());
        }
        return new Session(key, version, new Transcript(messages));
    }
}
