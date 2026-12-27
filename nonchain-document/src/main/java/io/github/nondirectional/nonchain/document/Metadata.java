package io.github.nondirectional.nonchain.document;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Snapshot JSON-like values. Reused containers are copied once per snapshot. */
final class Metadata {
    private record Snapshot(Object value, int height) {}
    private static final Snapshot VISITING = new Snapshot(null, 0);
    private final IdentityHashMap<Object, Snapshot> seen = new IdentityHashMap<>();

    private Metadata() {}

    @SuppressWarnings("unchecked")
    static Map<String, Object> copy(Map<String, ?> values) {
        Objects.requireNonNull(values, "metadata");
        return values.isEmpty() ? Map.of() : (Map<String, Object>) new Metadata().freeze(values, 0).value();
    }

    private Snapshot freeze(Object value, int depth) {
        if (depth > 32) {
            throw new IllegalArgumentException("Metadata nesting exceeds 32 levels");
        }
        Objects.requireNonNull(value, "metadata value");
        if (value instanceof String || value instanceof Boolean || value instanceof Byte
                || value instanceof Short || value instanceof Integer || value instanceof Long
                || value instanceof Float f && Float.isFinite(f) || value instanceof Double d && Double.isFinite(d)
                || value.getClass() == BigInteger.class || value.getClass() == BigDecimal.class) {
            return new Snapshot(value, 0);
        }
        var previous = seen.get(value);
        if (previous == VISITING) {
            throw new IllegalArgumentException("Cyclic metadata");
        }
        if (previous != null) {
            if (depth + previous.height() > 32) {
                throw new IllegalArgumentException("Metadata nesting exceeds 32 levels");
            }
            return previous;
        }
        seen.put(value, VISITING);
        int height = 0;
        Object result;
        if (value instanceof List<?> list) {
            var items = new ArrayList<>();
            for (Object item : list) {
                var child = freeze(item, depth + 1);
                height = Math.max(height, child.height() + 1);
                items.add(child.value());
            }
            result = List.copyOf(items);
        } else if (value instanceof Map<?, ?> map) {
            var fields = new LinkedHashMap<String, Object>();
            for (var field : map.entrySet()) {
                if (!(field.getKey() instanceof String key) || key.isBlank()) {
                    throw new IllegalArgumentException("Metadata keys must be non-blank strings");
                }
                var child = freeze(field.getValue(), depth + 1);
                height = Math.max(height, child.height() + 1);
                fields.put(key, child.value());
            }
            result = Collections.unmodifiableMap(fields);
        } else {
            throw new IllegalArgumentException("Unsupported metadata value");
        }
        var snapshot = new Snapshot(result, height);
        seen.put(value, snapshot);
        return snapshot;
    }
}
