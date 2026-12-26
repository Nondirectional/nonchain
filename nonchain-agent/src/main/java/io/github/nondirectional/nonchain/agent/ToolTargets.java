package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.JsonSchema;
import io.github.nondirectional.nonchain.model.ToolSchema;

import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** A fixed choice of values on one top-level, required string parameter. */
record ToolTargets(String field, List<String> names) {
    ToolTargets {
        names = List.copyOf(names);
        if (names.isEmpty() || names.stream().anyMatch(String::isBlank)
                || names.stream().distinct().count() != names.size()) {
            throw new IllegalArgumentException("Expected distinct nonempty targets");
        }
    }

    static ToolTargets of(Class<?> type, String field, String... names) {
        if (Arrays.stream(type.getRecordComponents()).noneMatch(component ->
                component.getName().equals(field) && component.getType() == String.class)) {
            throw new IllegalArgumentException("The target must be a required string field");
        }
        return new ToolTargets(field, List.of(names));
    }

    ToolSchema restrict(ToolSchema schema, List<String> allowed) {
        var definition = new LinkedHashMap<>(schema.parameters().definition());
        var properties = new LinkedHashMap<String, Object>();
        for (var entry : ((Map<?, ?>) definition.get("properties")).entrySet()) {
            var key = (String) entry.getKey();
            properties.put(key, field.equals(key) ? Map.of("type", "string", "enum", allowed) : entry.getValue());
        }
        definition.put("properties", properties);
        return new ToolSchema(schema.name(), schema.description(), new JsonSchema(definition));
    }

    @Override
    public String toString() {
        return "ToolTargets[redacted]";
    }
}
