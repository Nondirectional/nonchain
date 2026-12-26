package io.github.nondirectional.nonchain.model;

import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

/** One complete JSON object, parsed once for policy checks and typed binding. */
public final class ToolArguments {
    private final Map<String, Object> fields;

    private ToolArguments(Map<String, Object> fields) {
        this.fields = fields;
    }

    /** Empty argument text denotes an empty object. No trailing tokens or duplicate keys are allowed. */
    public static ToolArguments parse(String json) {
        var parsed = OutputJson.read(json == null || json.isBlank() ? "{}" : json);
        if (!(parsed instanceof Map<?, ?> object)) {
            throw new OutputValidationException("$");
        }
        var fields = new LinkedHashMap<String, Object>();
        object.forEach((key, value) -> fields.put((String) key, value));
        return new ToolArguments(fields);
    }

    /** Return a deep, immutable JSON view with BigInteger and BigDecimal numbers, preserving nulls. */
    public Map<String, Object> values() {
        return OutputBinding.dictionary(new OutputShape.JsonValue(), fields, "$");
    }

    /** Omit only the named top-level fields. The original input remains unchanged. */
    public ToolArguments without(Set<String> names) {
        var copy = new LinkedHashMap<>(fields);
        for (var name : Set.copyOf(names)) {
            copy.remove(name);
        }
        return new ToolArguments(copy);
    }

    Object bind(OutputShape shape) {
        return OutputBinding.bind(shape, fields, "$");
    }

    @Override
    public String toString() {
        return "ToolArguments[redacted]";
    }
}
