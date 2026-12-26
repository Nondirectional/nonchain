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
        checkToolGroups(entries);
    }

    /** Use the same pairing rules for stored history and the model's prepared messages. */
    static void checkToolGroups(List<Message> messages) {
        for (int i = 0; i < messages.size(); i++) {
            var message = messages.get(i);
            if (message.role() == Message.Role.TOOL) {
                throw new IllegalArgumentException("Unexpected tool result");
            }
            for (var call : message.toolCalls()) {
                if (++i >= messages.size() || !call.id().equals(messages.get(i).toolCallId())) {
                    throw new IllegalArgumentException("Missing or out-of-order tool result");
                }
            }
        }
    }

    @Override
    public String toString() {
        return "Transcript[entries=" + entries.size() + "]";
    }
}
