package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Objects;

/** A host-supplied UI notice. The optional kind and the text never enter model input or replay. */
public record RunNotice(RunId runId, String kind, String text) {
    public RunNotice {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(text, "text");
    }

    @Override
    public String toString() {
        return "RunNotice[runId=" + runId + "]";
    }
}
