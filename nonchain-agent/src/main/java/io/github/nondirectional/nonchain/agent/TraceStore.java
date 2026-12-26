package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Optional;

/** Store an immutable, already sanitized tree. The authenticated session key is not part of the export. */
public interface TraceStore {
    /** Save a complete trace atomically. A null trace is a no-op. */
    void save(SessionKey owner, RunTrace trace);

    /** Only match this exact scope. A missing run or null ID yields an empty result. */
    Optional<RunTrace> find(SessionKey owner, RunId runId);
}
