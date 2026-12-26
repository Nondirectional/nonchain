package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;

import java.util.ArrayList;
import java.util.List;

/** One model call's working copy. Preserve source boundaries until the request is ready for the adapter. */
record ModelContext(List<Message> prefix, List<Message> history, List<Message> current) {
    ModelContext {
        prefix = List.copyOf(prefix);
        history = List.copyOf(history);
        current = List.copyOf(current);
    }

    List<Message> messages() {
        var messages = new ArrayList<Message>(prefix.size() + history.size() + current.size());
        messages.addAll(prefix);
        messages.addAll(history);
        messages.addAll(current);
        return List.copyOf(messages);
    }

    /** Only the original user input may be normalized, for example from a text reference to an image. */
    void checkPrivateInput(List<Message> prepared) {
        int input = prefix.size() + history.size();
        if (prepared.size() != input + current.size()
                || !prepared.subList(0, prefix.size()).equals(prefix)
                || !prepared.subList(prefix.size(), input).equals(history)
                || prepared.get(input).role() != Message.Role.USER
                || !prepared.subList(input + 1, prepared.size()).equals(current.subList(1, current.size()))) {
            throw new IllegalStateException("Model preparation changed context trust or message order");
        }
    }

    @Override
    public String toString() {
        return "ModelContext[redacted]";
    }
}
