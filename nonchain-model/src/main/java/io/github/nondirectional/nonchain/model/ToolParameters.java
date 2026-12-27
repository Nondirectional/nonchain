package io.github.nondirectional.nonchain.model;

import java.util.Map;
import java.util.Objects;

/** Reusable schema and strict argument binding for a record supplied by the tool author. */
public final class ToolParameters<T extends Record> {
    private final Class<T> type;
    private final OutputShape shape;
    private final JsonSchema schema;

    private ToolParameters(Class<T> type) {
        this.type = Objects.requireNonNull(type, "input type");
        if (!type.isRecord()) {
            throw new IllegalArgumentException("Tool parameters require a record class");
        }
        shape = OutputShape.toolParameters(type);
        schema = new JsonSchema(shape.schema());
    }

    public static <T extends Record> ToolParameters<T> of(Class<T> type) {
        return new ToolParameters<>(type);
    }

    public JsonSchema schema() {
        return schema;
    }

    /** Missing argument text is equivalent to an empty object. Required fields still have to be present. */
    public T parse(String json) {
        return bind(ToolArguments.parse(json));
    }

    /** Inspect the actual bound fields, including any normalization by the host's record constructor. */
    public Map<String, Object> values(T input) {
        return ToolValues.ARGUMENTS.arguments(shape, input);
    }

    /**
     * Like {@code values(input)}, retaining finite Float and Double values, including signed zero.
     * Use this projection when comparing the inputs to a previously approved action.
     */
    public Map<String, Object> exactValues(T input) {
        return ToolValues.RESULT.arguments(shape, input);
    }

    /** Use the very same JSON object that was inspected by the host. */
    public T bind(ToolArguments arguments) {
        return type.cast(Objects.requireNonNull(arguments, "arguments").bind(shape));
    }
}
