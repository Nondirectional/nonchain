package io.github.nondirectional.nonchain.workflow;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Objects;

/** Locates the failed operation without retaining its exception or any business state. */
public record WorkflowFailure(RunId runId, String node, Code code, int maxSteps) {
    public enum Code { NODE_FAILED, ROUTE_FAILED, UNKNOWN_NODE, STEP_LIMIT, SNAPSHOT_FAILED }

    public WorkflowFailure {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(code, "code");
        if (node.isBlank() || maxSteps <= 0) {
            throw new IllegalArgumentException("Expected a node name and a positive step limit");
        }
    }

    @Override
    public String toString() {
        return "WorkflowFailure[runId=" + runId + ", code=" + code + "]";
    }
}
