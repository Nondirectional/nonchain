package io.github.nondirectional.nonchain.model;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** A model-visible message. Notifications and execution events are separate from model input. */
public record Message(Role role, List<ContentPart> parts, List<ToolCall> toolCalls, String toolCallId) {
    public enum Role { SYSTEM, USER, ASSISTANT, TOOL }

    public Message {
        Objects.requireNonNull(role, "role");
        parts = List.copyOf(parts);
        toolCalls = List.copyOf(toolCalls);
        if (role == Role.TOOL ? toolCallId == null || toolCallId.isBlank() : toolCallId != null) {
            throw new IllegalArgumentException("Only tool results must carry a call ID");
        }
        if (role != Role.ASSISTANT && !toolCalls.isEmpty()) {
            throw new IllegalArgumentException("Only assistant messages may request tools");
        }
        if (parts.isEmpty() && toolCalls.isEmpty()) {
            throw new IllegalArgumentException("A message needs content or tool calls");
        }
        if (role != Role.USER && parts.stream().anyMatch(part -> !(part instanceof TextPart))) {
            throw new IllegalArgumentException("Only user messages support images");
        }
        checkUniqueCalls(toolCalls);
    }

    static void checkUniqueCalls(List<ToolCall> calls) {
        var ids = new HashSet<String>();
        for (var call : calls) {
            if (!ids.add(call.id())) {
                throw new IllegalArgumentException("Duplicate tool call ID");
            }
        }
    }

    public static Message system(String text) {
        return new Message(Role.SYSTEM, List.of(new TextPart(text)), List.of(), null);
    }

    public static Message user(String text) {
        return user(new TextPart(text));
    }

    public static Message user(ContentPart... parts) {
        return new Message(Role.USER, List.of(parts), List.of(), null);
    }

    public static Message assistant(String text) {
        return assistant(text, List.of());
    }

    public static Message assistant(String text, List<ToolCall> calls) {
        return new Message(Role.ASSISTANT, text.isEmpty() && !calls.isEmpty()
                ? List.of() : List.of(new TextPart(text)), calls, null);
    }

    public static Message toolResult(String callId, String text) {
        return new Message(Role.TOOL, List.of(new TextPart(text)), List.of(), callId);
    }

    public String text() {
        return parts.stream().filter(TextPart.class::isInstance).map(TextPart.class::cast)
                .map(TextPart::value).collect(Collectors.joining());
    }

    @Override
    public String toString() {
        return "Message[role=" + role + ", parts=" + parts.size() + ", toolCalls=" + toolCalls.size() + "]";
    }
}
