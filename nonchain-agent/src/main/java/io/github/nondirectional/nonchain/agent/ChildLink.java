package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Objects;

/** The exact position of an admitted child. Positions start at one and do not depend on model call IDs. */
public record ChildLink(RunId parentRunId, RunId runId, int step, int position, boolean background) {
    public ChildLink {
        Objects.requireNonNull(parentRunId, "parent run");
        Objects.requireNonNull(runId, "child run");
        if (parentRunId.equals(runId) || step < 1 || position < 1) {
            throw new IllegalArgumentException("Invalid child link");
        }
    }
}
