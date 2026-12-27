package io.github.nondirectional.nonchain.agent;

import java.util.Objects;
import java.util.Optional;

/** A newly submitted child (empty event), followed by its metadata-only progress on a dedicated channel. */
public record ChildProgress(ChildLink link, Optional<RunEvent> event) {
    public ChildProgress {
        Objects.requireNonNull(link, "link");
        if (event.isPresent() && !link.runId().equals(event.get().runId())) {
            throw new IllegalArgumentException("Event belongs to a different run");
        }
    }
}
