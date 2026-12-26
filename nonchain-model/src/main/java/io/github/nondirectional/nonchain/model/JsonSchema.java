package io.github.nondirectional.nonchain.model;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** A provider-neutral snapshot of a JSON Schema document. Preserves object field order. */
public record JsonSchema(Map<String, Object> definition) {
    public JsonSchema {
        definition = freezeObject(Objects.requireNonNull(definition, "definition"), 0);
    }

    private static Map<String, Object> freezeObject(Map<?, ?> source, int depth) {
        var fields = new LinkedHashMap<String, Object>();
        // Never pass a callback that captures the mutable snapshot to the caller's map.
        for (var entry : source.entrySet()) {
            if (!(entry.getKey() instanceof String name)) {
                throw new IllegalArgumentException("JSON object keys must be strings");
            }
            fields.put(name, freeze(entry.getValue(), depth + 1));
        }
        return Collections.unmodifiableMap(fields);
    }

    private static Object freeze(Object value, int depth) {
        if (depth > 128) {
            throw new IllegalArgumentException("Schema is cyclic or too deeply nested");
        }
        if (value instanceof Map<?, ?> object) {
            return freezeObject(object, depth);
        }
        if (value instanceof List<?> list) {
            var snapshot = new ArrayList<>(list.size());
            for (Object entry : list) {
                snapshot.add(freeze(entry, depth + 1));
            }
            return Collections.unmodifiableList(snapshot);
        }
        if (value == null || value instanceof String || value instanceof Boolean
                || value instanceof Integer || value instanceof Long || value instanceof Short
                || value instanceof Byte || value.getClass() == BigDecimal.class || value.getClass() == BigInteger.class
                || value instanceof Double d && Double.isFinite(d)
                || value instanceof Float f && Float.isFinite(f)) {
            return value;
        }
        throw new IllegalArgumentException("Expected immutable JSON scalar, object or list");
    }

    @Override
    public String toString() {
        return "JsonSchema[fields=" + definition.size() + "]";
    }
}
