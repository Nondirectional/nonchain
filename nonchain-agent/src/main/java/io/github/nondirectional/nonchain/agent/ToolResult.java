package io.github.nondirectional.nonchain.agent;

import java.util.Objects;

/** A business value can contain text identical to an error code without becoming a denial. */
public sealed interface ToolResult {
    record Success(String content) implements ToolResult {
        public Success {
            Objects.requireNonNull(content, "content");
        }

        @Override
        public String toString() {
            return "Success[redacted]";
        }
    }

    enum DenialCode {
        TOOL_NOT_AVAILABLE, TOOL_DENIED, TOOL_TARGET_NOT_ALLOWED, TOOL_TARGET_NOT_FOUND, TOOL_AUTH_ERROR
    }

    record Denied(DenialCode code) implements ToolResult {
        public Denied {
            Objects.requireNonNull(code, "code");
        }
    }

    record Failed() implements ToolResult {}

    record Cancelled() implements ToolResult {}
}
