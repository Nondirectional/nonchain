package io.github.nondirectional.nonchain.agent;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

/** Canonical JSON data, detached from every mutable input. Integer values are represented as longs. */
final class TraceValues {
    static final int MAX_DEPTH = 32;
    static final int MAX_NAME_LENGTH = StoredJson.MAX_NAME_LENGTH;
    static final int MAX_STRING_LENGTH = StoredJson.MAX_STRING_LENGTH;

    private TraceValues() {}

    static Map<String, Object> freeze(Map<?, ?> values) {
        return copyMap(values, 0);
    }

    private static Map<String, Object> copyMap(Map<?, ?> values, int depth) {
        var copy = new TreeMap<String, Object>();
        for (var entry : values.entrySet()) {
            if (!(entry.getKey() instanceof String key)
                    || key.length() > MAX_NAME_LENGTH || copy.containsKey(key)) {
                throw new IllegalArgumentException("Invalid trace attribute key");
            }
            copy.put(key, copy(entry.getValue(), depth + 1));
        }
        return Collections.unmodifiableMap(copy);
    }

    private static Object copy(Object value, int depth) {
        if (depth > MAX_DEPTH) {
            throw new IllegalArgumentException("Trace attributes are too deeply nested");
        }
        return switch (value) {
            case null -> null;
            case String text when text.length() <= MAX_STRING_LENGTH -> text;
            case Boolean flag -> flag;
            case Byte b -> b.longValue();
            case Short s -> s.longValue();
            case Integer i -> i.longValue();
            case Long l -> l;
            case Double d when Double.isFinite(d) -> d;
            case Float f when Float.isFinite(f) -> f.doubleValue();
            case Map<?, ?> map -> copyMap(map, depth);
            case List<?> list -> {
                var result = new ArrayList<>();
                for (var item : list) {
                    result.add(copy(item, depth + 1));
                }
                yield Collections.unmodifiableList(result);
            }
            default -> throw new IllegalArgumentException("Unsupported trace attribute value");
        };
    }
}
