package io.github.nondirectional.nonchain.workflow;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/**
 * A synchronous notification for a trusted listener. Only WORKFLOW_END carries the completed path.
 * State is absent when the configured snapshotter could not provide a safe copy.
 */
public record WorkflowEvent<S>(RunId runId, Type type, Optional<String> node, Optional<S> state,
                               Optional<WorkflowFailure> failure, List<String> executedNodes) {
    public enum Type { WORKFLOW_START, NODE_START, NODE_END, NODE_ERROR, WORKFLOW_ERROR, WORKFLOW_END }

    public WorkflowEvent {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(node, "node");
        Objects.requireNonNull(state, "state");
        Objects.requireNonNull(failure, "failure");
        executedNodes = List.copyOf(executedNodes);
    }

    @Override
    public String toString() {
        return "WorkflowEvent[runId=" + runId + ", type=" + type + "]";
    }
}
