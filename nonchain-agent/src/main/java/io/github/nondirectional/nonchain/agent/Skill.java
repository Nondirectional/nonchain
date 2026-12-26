package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolParameters;
import io.github.nondirectional.nonchain.model.ToolSchema;

import java.util.Objects;
import java.util.function.Supplier;

/** A shareable description and a host-owned, concurrency-safe source of trusted instructions. */
public final class Skill {
    private record NoArguments() {}

    private static final ToolParameters<NoArguments> PARAMETERS = ToolParameters.of(NoArguments.class);
    private final ToolSchema schema;
    private final Supplier<String> source;
    private final boolean userMessage;

    private Skill(String name, String description, Supplier<String> source, boolean userMessage) {
        if (description == null || description.isBlank()) {
            throw new IllegalArgumentException("Missing skill description");
        }
        schema = new ToolSchema(name, description, PARAMETERS.schema());
        this.source = Objects.requireNonNull(source, "skill source");
        this.userMessage = userMessage;
    }

    /** Load the body only on an authorized activation. Discovery only uses the name and description. */
    public static Skill of(String name, String description, Supplier<String> source) {
        return new Skill(name, description, source, false);
    }

    /** A fixed, trusted instruction. */
    public static Skill of(String name, String description, String content) {
        requireContent(content);
        return of(name, description, () -> content);
    }

    /** Return a copy that explicitly uses the user role and a named skill boundary. */
    public Skill asUserMessage() {
        return new Skill(name(), description(), source, true);
    }

    public String name() {
        return schema.name();
    }

    public String description() {
        return schema.description();
    }

    ToolSchema schema() {
        return schema;
    }

    boolean userMessage() {
        return userMessage;
    }

    static void validateArguments(String arguments) {
        PARAMETERS.parse(arguments);
    }

    String load() {
        return requireContent(source.get());
    }

    private static String requireContent(String content) {
        if (content == null || content.isBlank()) {
            throw new IllegalArgumentException("Missing skill content");
        }
        return content;
    }

    @Override
    public String toString() {
        return "Skill[redacted]";
    }
}
