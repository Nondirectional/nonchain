package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;

import java.util.List;

/** Snapshot of actual interactions. System instructions are supplied separately by the host. */
public record Transcript(List<Message> entries) {
    public Transcript {
        entries = List.copyOf(entries);
        if (entries.stream().anyMatch(m -> m.role() == Message.Role.SYSTEM)) {
            throw new IllegalArgumentException("System instructions cannot be stored in a transcript");
        }
    }

    @Override
    public String toString() {
        return "Transcript[entries=" + entries.size() + "]";
    }
}
