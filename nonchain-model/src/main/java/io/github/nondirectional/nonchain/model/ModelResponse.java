package io.github.nondirectional.nonchain.model;

import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** The authoritative result of either a synchronous or a streaming call. */
public record ModelResponse(String text, String thinking, List<ToolCall> toolCalls,
                            StopReason stopReason, Optional<TokenUsage> usage) {
    public ModelResponse {
        Objects.requireNonNull(text, "text");
        Objects.requireNonNull(thinking, "thinking");
        toolCalls = List.copyOf(toolCalls);
        Objects.requireNonNull(stopReason, "stopReason");
        Objects.requireNonNull(usage, "usage");
        Message.checkUniqueCalls(toolCalls);
        boolean requestsTools = !toolCalls.isEmpty();
        if ((stopReason == StopReason.TOOL_CALLS) != requestsTools) {
            throw new IllegalArgumentException("Tool calls and stop reason must agree");
        }
    }

    public static ModelResponse text(String text) {
        return new ModelResponse(text, "", List.of(), StopReason.STOP, Optional.empty());
    }

    public static ModelResponse tools(List<ToolCall> calls) {
        return new ModelResponse("", "", calls, StopReason.TOOL_CALLS, Optional.empty());
    }

    public ModelResponse withUsage(TokenUsage value) {
        return new ModelResponse(text, thinking, toolCalls, stopReason, Optional.of(value));
    }

    public Message asMessage() {
        return Message.assistant(text, toolCalls);
    }

    public String requireText() {
        if (stopReason != StopReason.STOP) {
            throw new IllegalStateException("Model did not complete a text answer: " + stopReason);
        }
        return text;
    }

    @Override
    public String toString() {
        return "ModelResponse[stopReason=" + stopReason + ", toolCalls=" + toolCalls.size()
                + ", usage=" + usage + "]";
    }
}
