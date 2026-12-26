package io.github.nondirectional.nonchain.model;

import java.util.Objects;

/**
 * A strict, reusable JSON contract for a host-supplied record class.
 * Field order, required fields and nested types come from the record components.
 */
public final class StructuredOutput<T> {
    private final Class<T> type;
    private final OutputShape shape;
    private final JsonSchema schema;

    private StructuredOutput(Class<T> type) {
        this.type = Objects.requireNonNull(type, "type");
        if (!type.isRecord()) {
            throw new IllegalArgumentException("Structured output requires a record class");
        }
        this.shape = OutputShape.describe(type);
        this.schema = new JsonSchema(shape.schema());
    }

    public static <T> StructuredOutput<T> of(Class<T> type) {
        return new StructuredOutput<>(type);
    }

    public JsonSchema schema() {
        return schema;
    }

    /** Accept a complete result from either generation mode. Reject partial output before parsing. */
    public T parse(ModelResponse response) {
        return parse(response.requireText());
    }

    /**
     * @throws OutputParseException for invalid JSON, including duplicate keys and trailing input
     * @throws OutputValidationException if a valid value cannot be bound to this record
     */
    public T parse(String json) {
        var value = OutputJson.read(Objects.requireNonNull(json, "json"));
        return type.cast(OutputBinding.bind(shape, value, "$"));
    }
}
