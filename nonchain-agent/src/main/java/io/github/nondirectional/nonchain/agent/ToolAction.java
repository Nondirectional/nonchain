package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;

import java.util.Objects;

/** One action in the model's original call order. Only the authorized caller can inspect its content. */
public record ToolAction(String callId, ToolResult result) {
    public ToolAction {
        if (callId == null || callId.isBlank()) {
            throw new IllegalArgumentException("Missing tool call ID");
        }
        Objects.requireNonNull(result, "result");
    }

    Message asMessage() {
        return Message.toolResult(callId, modelText(result));
    }

    static String modelText(ToolResult result) {
        return switch (result) {
            case ToolResult.Executed executed -> executed.content();
            case ToolResult.Denied denied -> denied.code().name();
            case ToolResult.Cancelled ignored -> "TOOL_CANCELLED";
        };
    }

    static long index(int step, int position) {
        return ((long) step << 32) | position;
    }

    @Override
    public String toString() {
        return "ToolAction[result=" + result + "]";
    }
}
