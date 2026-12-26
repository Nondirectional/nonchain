package io.github.nondirectional.nonchain.openai;

import io.github.nondirectional.nonchain.model.Message;

import java.util.ArrayList;
import java.util.List;

final class MessageNormalizer {
    private MessageNormalizer() {}

    static List<Message> normalize(List<Message> messages, boolean multipleSystemMessages) {
        var output = new ArrayList<Message>(messages.size());
        var deferred = new ArrayList<Message>();
        int pending = 0;
        for (var message : messages) {
            if (message.role() == Message.Role.SYSTEM) {
                var adapted = multipleSystemMessages || output.isEmpty() ? message
                        : Message.user("[Framework System Instruction]\n" + message.text());
                if (pending == 0) {
                    output.add(adapted);
                } else {
                    deferred.add(adapted);
                }
                continue;
            }
            output.add(message);
            if (!message.toolCalls().isEmpty()) {
                pending = message.toolCalls().size();
            } else if (message.role() == Message.Role.TOOL && pending > 0 && --pending == 0) {
                output.addAll(deferred);
                deferred.clear();
            }
        }
        // Preserve incomplete input for the common sequence validator to reject.
        output.addAll(deferred);
        return List.copyOf(output);
    }
}
