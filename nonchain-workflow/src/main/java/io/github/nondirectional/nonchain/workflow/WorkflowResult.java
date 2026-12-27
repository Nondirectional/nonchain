package io.github.nondirectional.nonchain.workflow;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** The current state belongs to the caller. A snapshot failure omits only the last history entry. */
public record WorkflowResult<S>(RunId runId, S state, List<S> history, List<String> executedNodes,
                                Optional<WorkflowFailure> failure) {
    public WorkflowResult {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(state, "state");
        history = List.copyOf(history);
        executedNodes = List.copyOf(executedNodes);
        failure.ifPresent(error -> {
            if (!runId.equals(error.runId())) {
                throw new IllegalArgumentException("Failure belongs to a different run");
            }
        });
        int expected = executedNodes.size() + 1;
        if (failure.map(WorkflowFailure::code).orElse(null) == WorkflowFailure.Code.SNAPSHOT_FAILED) {
            expected--;
        }
        if (history.size() != expected) {
            throw new IllegalArgumentException("Snapshot count does not match completed steps");
        }
    }

    @Override
    public String toString() {
        return "WorkflowResult[runId=" + runId + ", completed=" + executedNodes.size() + ", failure=" + failure + "]";
    }
}
