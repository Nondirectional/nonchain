package io.github.nondirectional.nonchain.model;

import java.lang.invoke.MethodType;
import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** Project declared fields without serializing host objects or reparsing normalized numbers. */
enum ToolValues {
    ARGUMENTS, RESULT;

    static Map<String, Object> arguments(OutputShape shape, Record value) {
        // ToolParameters always has a record root, projected to a map with declared string keys.
        @SuppressWarnings("unchecked")
        var fields = (Map<String, Object>) ARGUMENTS.snapshot(shape, value);
        return fields;
    }

    @SuppressWarnings("removal")
    Object snapshot(OutputShape shape, Object value) {
        try {
            return project(shape, value, 0);
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable invalid) {
            // An accessor or iterator can fail with sensitive data. Do not attach the exception.
            throw new OutputValidationException("$");
        }
    }

    private Object project(OutputShape shape, Object value, int depth) throws ReflectiveOperationException {
        if (shape instanceof OutputShape.JsonValue json) {
            return switch (value) {
                case null -> null;
                case Map<?, ?> fields -> object(json, fields, depth);
                case List<?> values -> list(json, values, depth);
                default -> scalar(value);
            };
        }
        var type = shape.type();
        if (type.isPrimitive()) {
            type = MethodType.methodType(type).wrap().returnType();
        }
        if (!type.isInstance(value)) {
            throw new OutputValidationException("$");
        }
        return switch (shape) {
            case OutputShape.RecordType record -> record(record, value, depth);
            case OutputShape.Sequence sequence -> {
                if (!type.isArray()) {
                    yield list(sequence.element(), (Iterable<?>) value, depth);
                }
                checkContainer(depth);
                var items = new ArrayList<>(Array.getLength(value));
                for (int i = 0; i < Array.getLength(value); i++) {
                    items.add(project(sequence.element(), Array.get(value, i), depth + 1));
                }
                yield Collections.unmodifiableList(items);
            }
            case OutputShape.Dictionary dictionary -> object(dictionary.element(), (Map<?, ?>) value, depth);
            case OutputShape.Maybe maybe -> {
                var optional = (Optional<?>) value;
                yield optional.isEmpty() ? null : project(maybe.element(), optional.get(), depth);
            }
            case OutputShape.Scalar ignored -> value instanceof Enum<?> constant ? constant.name() : scalar(value);
            case OutputShape.JsonValue ignored -> throw new AssertionError();
        };
    }

    @SuppressWarnings("removal")
    private Map<String, Object> record(OutputShape.RecordType record, Object value, int depth)
            throws ReflectiveOperationException {
        checkContainer(depth);
        var fields = new LinkedHashMap<String, Object>();
        var components = record.type().getRecordComponents();
        for (int i = 0; i < components.length; i++) {
            var field = record.fields().get(i);
            var accessor = components[i].getAccessor();
            if (!accessor.trySetAccessible()) {
                throw new OutputValidationException("$");
            }
            try {
                fields.put(field.name(), project(field.shape(), accessor.invoke(value), depth + 1));
            } catch (InvocationTargetException invalid) {
                if (invalid.getCause() instanceof VirtualMachineError fatal) {
                    throw fatal;
                }
                if (invalid.getCause() instanceof ThreadDeath fatal) {
                    throw fatal;
                }
                throw invalid;
            }
        }
        return Collections.unmodifiableMap(fields);
    }

    private Map<String, Object> object(OutputShape element, Map<?, ?> fields, int depth)
            throws ReflectiveOperationException {
        checkContainer(depth);
        var values = new LinkedHashMap<String, Object>();
        for (var entry : fields.entrySet()) {
            if (!(entry.getKey() instanceof String name) || values.containsKey(name)) {
                throw new OutputValidationException("$");
            }
            values.put(name, project(element, entry.getValue(), depth + 1));
        }
        return Collections.unmodifiableMap(values);
    }

    private List<Object> list(OutputShape element, Iterable<?> values, int depth) throws ReflectiveOperationException {
        checkContainer(depth);
        var items = new ArrayList<>();
        for (var item : values) {
            items.add(project(element, item, depth + 1));
        }
        return Collections.unmodifiableList(items);
    }

    private static void checkContainer(int depth) {
        // Count the container itself, including empty maps and arrays, just as the parser does.
        if (depth >= OutputJson.MAX_NESTING_DEPTH) {
            throw new OutputValidationException("$");
        }
    }

    private Object scalar(Object value) {
        return switch (value) {
            case String text -> text;
            case Boolean flag -> flag;
            case Byte number -> BigInteger.valueOf(number);
            case Short number -> BigInteger.valueOf(number);
            case Integer number -> BigInteger.valueOf(number);
            case Long number -> BigInteger.valueOf(number);
            case BigInteger number when value.getClass() == BigInteger.class -> number;
            case BigDecimal number when value.getClass() == BigDecimal.class -> number;
            // Keep the original floating-point representation for output, including negative zero.
            case Float number when Float.isFinite(number) ->
                    this == RESULT ? number : new BigDecimal(number.toString());
            case Double number when Double.isFinite(number) ->
                    this == RESULT ? number : BigDecimal.valueOf(number);
            default -> throw new OutputValidationException("$");
        };
    }
}
