package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.TokenUsage;

import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** Terminal metadata only. The result body is delivered separately after checking the original action. */
public record ChildRun(ChildLink link, RunStatus status, int modelCalls, Optional<TokenUsage> usage,
                       OptionalLong contextWindow) {
    public ChildRun {
        Objects.requireNonNull(link, "link");
        Objects.requireNonNull(usage, "usage");
        if (!status.terminal() || modelCalls < 0 || modelCalls == 0 && usage.isPresent()
                || contextWindow.orElse(1) <= 0) {
            throw new IllegalArgumentException("Invalid child run");
        }
    }
}
