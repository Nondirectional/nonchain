package io.github.nondirectional.nonchain.agent;

import java.util.Objects;

/** A business value can contain text identical to an error code without becoming a denial. */
public sealed interface ToolResult {
    /** The only results a host may process after the handler has run. */
    sealed interface Executed extends ToolResult permits Success, Failed {
        String content();
    }

    record Success(String content) implements Executed {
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

    /** Only pass text safe for the model. The framework never includes a handler's exception. */
    record Failed(String content) implements Executed {
        public Failed() {
            this("TOOL_FAILED");
        }

        public Failed {
            Objects.requireNonNull(content, "content");
        }

        @Override
        public String toString() {
            return "Failed[redacted]";
        }
    }

    record Cancelled() implements ToolResult {}
}
