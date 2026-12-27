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
        for (int i = 0; i < messages.size();) {
            int end = groupEnd(messages, i);
            if (end < 0) {
                throw new IllegalArgumentException("Incomplete or out-of-order tool group");
            }
            i = end;
        }
    }

    /** Exclusive end of a single message or its complete call group. Negative means invalid at this offset. */
    static int groupEnd(List<Message> messages, int start) {
        var message = messages.get(start);
        if (message.role() == Message.Role.TOOL) {
            return -1;
        }
        int end = start + 1;
        for (var call : message.toolCalls()) {
            if (end == messages.size() || !call.id().equals(messages.get(end).toolCallId())) {
                return -1;
            }
            end++;
        }
        return end;
    }

    @Override
    public String toString() {
        return "Transcript[entries=" + entries.size() + "]";
    }
}
