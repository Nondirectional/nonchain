package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.TokenUsage;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** Owned by the thread advancing one run. Results receive a snapshot. */
final class RunState {
    private final List<Step> steps = new ArrayList<>();
    private Optional<TokenUsage> usage = Optional.empty();
    private String output = "";
    private OptionalLong window = OptionalLong.empty();

    void contextWindow(OptionalLong value) {
        window = value;
    }

    int nextStep() {
        return steps.size() + 1;
    }

    void record(Step step) {
        if (step.number() != nextStep()) {
            throw new IllegalStateException("Out-of-order step");
        }
        var reported = step.response().usage();
        usage = steps.isEmpty() ? reported : usage.flatMap(total -> reported.map(total::plus));
        steps.add(step);
        output = step.response().text();
    }

    RunResult finish(RunId id, RunStatus status) {
        return new RunResult(id, status, output, steps, usage, window, Optional.empty());
    }

    RunResult fail(RunId id, RunFailure failure) {
        return new RunResult(id, RunStatus.FAILED, output, steps, usage, window, Optional.of(failure));
    }
}
