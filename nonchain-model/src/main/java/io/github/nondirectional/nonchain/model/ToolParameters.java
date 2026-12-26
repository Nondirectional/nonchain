package io.github.nondirectional.nonchain.model;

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
        var value = OutputJson.read(json == null || json.isBlank() ? "{}" : json);
        return type.cast(OutputBinding.bind(shape, value, "$"));
    }
}
