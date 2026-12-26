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
        return Message.toolResult(callId, switch (result) {
            case ToolResult.Success success -> success.content();
            case ToolResult.Denied denied -> denied.code().name();
            case ToolResult.Failed ignored -> "TOOL_FAILED";
            case ToolResult.Cancelled ignored -> "TOOL_CANCELLED";
        });
    }

    @Override
    public String toString() {
        return "ToolAction[result=" + result + "]";
    }
}
