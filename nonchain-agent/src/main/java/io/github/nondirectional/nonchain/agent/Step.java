package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;

import java.util.Objects;

/** One completed model interaction. Numbering restarts at one in each run. */
public record Step(int number, ModelResponse response) {
    public Step {
        if (number <= 0) {
            throw new IllegalArgumentException("Step numbers start at one");
        }
        Objects.requireNonNull(response, "response");
    }

    @Override
    public String toString() {
        return "Step[number=" + number + ", stopReason=" + response.stopReason() + "]";
    }
}
