package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.LinkedHashMap;
import java.util.Objects;
import java.util.Optional;

/** Bounded by complete runs, evicting the least recently accessed run across all sessions. */
public final class InMemoryTraceStore implements TraceStore {
    private record Key(SessionKey owner, RunId id) {}

    private final int capacity;
    private final LinkedHashMap<Key, RunTrace> traces = new LinkedHashMap<>(16, 0.75f, true);

    public InMemoryTraceStore(int capacity) {
        if (capacity < 1) {
            throw new IllegalArgumentException("Trace capacity must be positive");
        }
        this.capacity = capacity;
    }

    @Override
    public synchronized void save(SessionKey owner, RunTrace trace) {
        Objects.requireNonNull(owner, "owner");
        if (trace != null) {
            traces.put(new Key(owner, trace.runId()), trace);
            if (traces.size() > capacity) {
                traces.pollFirstEntry();
            }
        }
    }

    @Override
    public synchronized Optional<RunTrace> find(SessionKey owner, RunId runId) {
        Objects.requireNonNull(owner, "owner");
        return Optional.ofNullable(traces.get(new Key(owner, runId)));
    }

    public synchronized int size() {
        return traces.size();
    }
}
