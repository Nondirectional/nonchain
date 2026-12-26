package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.TokenUsage;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** Content-bearing result for the authorized caller. A partial answer may accompany a non-success state. */
public record RunResult(RunId runId, RunStatus status, String output, List<Step> steps,
                        Optional<TokenUsage> usage, OptionalLong contextWindow, Optional<RunFailure> failure,
                        List<ToolEffect> effects) {
    public RunResult(RunId runId, RunStatus status, String output, List<Step> steps,
                     Optional<TokenUsage> usage, OptionalLong contextWindow, Optional<RunFailure> failure) {
        this(runId, status, output, steps, usage, contextWindow, failure, List.of());
    }

    public RunResult {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(output, "output");
        steps = List.copyOf(steps);
        effects = List.copyOf(effects);
        long previous = 0;
        for (var effect : effects) {
            if (!runId.equals(effect.runId()) || effect.status() == ToolEffect.Status.PENDING
                    || effect.index() <= previous) {
                throw new IllegalArgumentException("Inconsistent tool operation history");
            }
            previous = effect.index();
        }
        Objects.requireNonNull(usage, "usage");
        Objects.requireNonNull(contextWindow, "contextWindow");
        Objects.requireNonNull(failure, "failure");
        if (!status.terminal() || (status == RunStatus.FAILED) != failure.isPresent()) {
            throw new IllegalArgumentException("Inconsistent run status or failure");
        }
    }

    @Override
    public String toString() {
        return "RunResult[id=" + runId + ", status=" + status + ", steps=" + steps.size()
                + ", usage=" + usage + ", failure=" + failure + "]";
    }
}
