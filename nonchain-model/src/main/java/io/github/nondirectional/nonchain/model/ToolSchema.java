package io.github.nondirectional.nonchain.model;

import java.util.Objects;

/** The model sees a description and parameters, never an executable handler. */
public record ToolSchema(String name, String description, JsonSchema parameters) {
    public ToolSchema {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Tool name must not be blank");
        }
        Objects.requireNonNull(description, "description");
        Objects.requireNonNull(parameters, "parameters");
    }

    @Override
    public String toString() {
        return "ToolSchema[redacted]";
    }
}
