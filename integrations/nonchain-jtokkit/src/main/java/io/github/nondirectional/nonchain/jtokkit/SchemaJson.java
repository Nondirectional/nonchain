package io.github.nondirectional.nonchain.jtokkit;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import io.github.nondirectional.nonchain.model.JsonSchema;
import io.github.nondirectional.nonchain.model.ToolSchema;

import java.io.IOException;
import java.io.StringWriter;
import java.util.List;
import java.util.Map;

/** Encode the full schema in snapshot order, including field names and JSON escaping. */
final class SchemaJson {
    private static final JsonFactory JSON = new JsonFactory();

    private SchemaJson() {}

    static String function(ToolSchema tool) {
        return encode(tool, tool.parameters());
    }

    static String document(JsonSchema schema) {
        return encode(null, schema);
    }

    private static String encode(ToolSchema tool, JsonSchema schema) {
        var buffer = new StringWriter();
        try (var out = JSON.createGenerator(buffer)) {
            if (tool != null) {
                out.writeStartObject();
                out.writeStringField("name", tool.name());
                out.writeStringField("description", tool.description());
                out.writeFieldName("parameters");
            }
            write(out, schema.definition());
            if (tool != null) {
                out.writeEndObject();
            }
        } catch (IOException failure) {
            throw new IllegalArgumentException("Unable to estimate schema");
        }
        return buffer.toString();
    }

    private static void write(JsonGenerator out, Object value) throws IOException {
        switch (value) {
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
            case String text -> out.writeString(text);
            case Number number -> out.writeNumber(number.toString());
            case Boolean flag -> out.writeBoolean(flag);
            case null -> out.writeNull();
            default -> throw new IllegalArgumentException("Unsupported schema value");
        }
    }
}
