package io.github.nondirectional.nonchain.model;

import java.util.Objects;

/** A completed model request to invoke a named tool. Arguments are untrusted JSON text. */
public record ToolCall(String id, String name, String arguments) {
    public ToolCall {
        if (id == null || id.isBlank() || name == null || name.isBlank()) {
            throw new IllegalArgumentException("A tool call requires an ID and name");
        }
        Objects.requireNonNull(arguments, "arguments");
    }

    @Override
    public String toString() {
        return "ToolCall[redacted]";
    }
}
