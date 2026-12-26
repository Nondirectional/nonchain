package io.github.nondirectional.nonchain.model;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;

import java.io.IOException;
import java.io.StringWriter;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Format only the declared business value. Never fall back to serializing an arbitrary host object. */
public final class ToolOutput<T> {
    private static final JsonFactory FACTORY = new JsonFactory();
    private final OutputShape shape;

    private ToolOutput(Class<T> type) {
        shape = OutputShape.toolParameters(Objects.requireNonNull(type, "result type"));
        if (!(shape instanceof OutputShape.RecordType || shape instanceof OutputShape.Scalar)) {
            throw new IllegalArgumentException("Expected a scalar or record tool result");
        }
    }

    public static <T> ToolOutput<T> of(Class<T> type) {
        return new ToolOutput<>(type);
    }

    /** Plain strings stay plain. All other values become one JSON value. */
    public String format(T value) {
        if (shape.type() == String.class && value instanceof String text) {
            return text;
        }
        var data = ToolValues.RESULT.snapshot(shape, value);
        var result = new StringWriter();
        try (var writer = FACTORY.createGenerator(result)) {
            write(writer, data);
        } catch (IOException invalid) {
            throw new OutputValidationException("$");
        }
        return result.toString();
    }

    private static void write(JsonGenerator out, Object value) throws IOException {
        switch (value) {
            case null -> out.writeNull();
            case String text -> out.writeString(text);
            case Boolean flag -> out.writeBoolean(flag);
            case BigInteger number -> out.writeNumber(number);
            case BigDecimal number -> out.writeNumber(number);
            case Float number -> out.writeNumber(number);
            case Double number -> out.writeNumber(number);
            case Map<?, ?> fields -> {
                out.writeStartObject();
                for (var field : fields.entrySet()) {
                    out.writeFieldName((String) field.getKey());
                    write(out, field.getValue());
                }
                out.writeEndObject();
            }
            case List<?> items -> {
                out.writeStartArray();
                for (var item : items) {
                    write(out, item);
                }
                out.writeEndArray();
            }
            default -> throw new OutputValidationException("$");
        }
    }
}
