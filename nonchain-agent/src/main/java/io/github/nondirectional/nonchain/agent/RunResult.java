package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.TokenUsage;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** Content-bearing result for the authorized caller. A partial answer may accompany a non-success state. */
public record RunResult(RunId runId, RunStatus status, String output, List<Step> steps,
                        Optional<TokenUsage> usage, OptionalLong contextWindow, Optional<RunFailure> failure,
                        List<ToolEffect> effects, List<TokenEstimate> estimates, List<ChildRun> children) {
    public RunResult(RunId runId, RunStatus status, String output, List<Step> steps,
                     Optional<TokenUsage> usage, OptionalLong contextWindow, Optional<RunFailure> failure,
                     List<ToolEffect> effects, List<TokenEstimate> estimates) {
        this(runId, status, output, steps, usage, contextWindow, failure, effects, estimates, List.of());
    }

    public RunResult(RunId runId, RunStatus status, String output, List<Step> steps,
                     Optional<TokenUsage> usage, OptionalLong contextWindow, Optional<RunFailure> failure,
                     List<ToolEffect> effects) {
        this(runId, status, output, steps, usage, contextWindow, failure, effects, List.of());
    }

    public RunResult(RunId runId, RunStatus status, String output, List<Step> steps,
                     Optional<TokenUsage> usage, OptionalLong contextWindow, Optional<RunFailure> failure) {
        this(runId, status, output, steps, usage, contextWindow, failure, List.of());
    }

    public RunResult {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(output, "output");
        steps = List.copyOf(steps);
        effects = List.copyOf(effects);
        estimates = List.copyOf(estimates);
        children = List.copyOf(children);
        var seen = new HashSet<RunId>();
        for (var child : children) {
            if (!runId.equals(child.link().parentRunId()) || !seen.add(child.link().runId())) {
                throw new IllegalArgumentException("Unrelated or duplicate child run");
            }
        }
        int lastStep = 0;
        for (var estimate : estimates) {
            if (estimate.step() < lastStep || estimate.step() > (long) steps.size() + 1) {
                throw new IllegalArgumentException("Inconsistent estimate history");
            }
            lastStep = estimate.step();
        }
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

    RunResult withChildren(List<ChildRun> results) {
        if (results.isEmpty()) {
            return this;
        }
        var total = usage;
        for (var child : results) {
            if (child.modelCalls() > 0) {
                // A missing report on a real call makes the aggregate unknown. A rejected request adds nothing.
                try {
                    total = total.flatMap(parent -> child.usage().map(parent::plus));
                } catch (ArithmeticException overflow) {
                    total = Optional.empty();
                }
            }
        }
        return new RunResult(runId, status, output, steps, total, contextWindow, failure, effects, estimates, results);
    }

    @Override
    public String toString() {
        return "RunResult[id=" + runId + ", status=" + status + ", steps=" + steps.size()
                + ", usage=" + usage + ", failure=" + failure + "]";
    }
}
