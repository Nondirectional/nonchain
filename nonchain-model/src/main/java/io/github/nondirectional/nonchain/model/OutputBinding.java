package io.github.nondirectional.nonchain.model;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Bind only the types approved by the host's record declaration. No input-directed class lookup. */
final class OutputBinding {
    private OutputBinding() {}

    static Object bind(OutputShape shape, Object input, String path) {
        return switch (shape) {
            case OutputShape.RecordType record -> record(record, input, path);
            case OutputShape.Sequence sequence -> sequence(sequence, input, path);
            case OutputShape.Scalar scalar -> scalar(scalar.type(), input, path);
            case OutputShape.Dictionary dictionary -> dictionary(dictionary.element(), input, path);
            case OutputShape.JsonValue json -> jsonValue(json, input, path);
            case OutputShape.Maybe maybe -> input == null ? Optional.empty()
                    : Optional.of(bind(maybe.element(), input, path));
        };
    }

    private static Object record(OutputShape.RecordType record, Object input, String path) {
        if (!(input instanceof Map<?, ?> object)) {
            throw new OutputValidationException(path);
        }
        // A missing optional field must not make room for an undeclared field.
        long declared = record.fields().stream().filter(field -> object.containsKey(field.name())).count();
        if (object.size() != declared) {
            throw new OutputValidationException(path);
        }
        var args = new Object[record.fields().size()];
        for (int index = 0; index < args.length; index++) {
            var field = record.fields().get(index);
            args[index] = bind(field.shape(), object.get(field.name()), path + "." + field.name());
        }
        try {
            return record.constructor().newInstance(args);
        } catch (InvocationTargetException rejected) {
            if (rejected.getCause() instanceof VirtualMachineError fatal) {
                throw fatal;
            }
            throw new OutputValidationException(path);
        } catch (ReflectiveOperationException inaccessible) {
            throw new OutputValidationException(path);
        }
    }

    @SuppressWarnings("removal")
    private static Object sequence(OutputShape.Sequence sequence, Object input, String path) {
        if (!(input instanceof List<?> list)) {
            throw new OutputValidationException(path);
        }
        if (sequence.type().isArray()) {
            Object array = Array.newInstance(sequence.type().componentType(), list.size());
            for (int i = 0; i < list.size(); i++) {
                Array.set(array, i, bind(sequence.element(), list.get(i), path + "[" + i + "]"));
            }
            return array;
        }
        var values = new ArrayList<>(list.size());
        for (int i = 0; i < list.size(); i++) {
            values.add(bind(sequence.element(), list.get(i), path + "[" + i + "]"));
        }
        if (sequence.type() == Set.class) {
            try {
                // Host records can run arbitrary hashCode/equals code, including throwing with private input.
                return Collections.unmodifiableSet(new LinkedHashSet<>(values));
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable rejected) {
                throw new OutputValidationException(path);
            }
        }
        return List.copyOf(values);
    }

    static Map<String, Object> dictionary(OutputShape element, Object input, String path) {
        if (!(input instanceof Map<?, ?> object)) {
            throw new OutputValidationException(path);
        }
        var values = new LinkedHashMap<String, Object>();
        for (var field : object.entrySet()) {
            // Dynamic keys can contain private input and must not appear in validation errors.
            values.put((String) field.getKey(), bind(element, field.getValue(), path));
        }
        return Collections.unmodifiableMap(values);
    }

    private static Object jsonValue(OutputShape.JsonValue json, Object input, String path) {
        return switch (input) {
            case null -> null;
            case String value -> value;
            case Boolean value -> value;
            case OutputJson.Numeric number -> scalar(number.integral() ? BigInteger.class : BigDecimal.class,
                    number, path);
            case Map<?, ?> map -> dictionary(json, map, path);
            case List<?> list -> list.stream().map(item -> jsonValue(json, item, path)).toList();
            default -> throw new OutputValidationException(path);
        };
    }

    private static Object scalar(Class<?> type, Object input, String path) {
        if (type == String.class && input instanceof String
                || (type == boolean.class || type == Boolean.class) && input instanceof Boolean) {
            return input;
        }
        if (type.isEnum() && input instanceof String name) {
            for (var value : type.getEnumConstants()) {
                if (((Enum<?>) value).name().equals(name)) {
                    return value;
                }
            }
        }
        if (input instanceof OutputJson.Numeric number) {
            try {
                return number(type, number, path);
            } catch (ArithmeticException | NumberFormatException invalid) {
                throw new OutputValidationException(path);
            }
        }
        throw new OutputValidationException(path);
    }

    private static Object number(Class<?> type, OutputJson.Numeric literal, String path) {
        if (type == BigDecimal.class) {
            return new BigDecimal(literal.text());
        }
        if (type == double.class || type == Double.class) {
            double result = Double.parseDouble(literal.text());
            if (!Double.isFinite(result) || result == 0 && new BigDecimal(literal.text()).signum() != 0) {
                throw new OutputValidationException(path);
            }
            return result;
        }
        if (type == float.class || type == Float.class) {
            float result = Float.parseFloat(literal.text());
            if (!Float.isFinite(result) || result == 0 && new BigDecimal(literal.text()).signum() != 0) {
                throw new OutputValidationException(path);
            }
            return result;
        }
        if (literal.integral()) {
            var integer = new BigInteger(literal.text());
            if (type == BigInteger.class) return integer;
            if (type == long.class || type == Long.class) return integer.longValueExact();
            if (type == int.class || type == Integer.class) return integer.intValueExact();
            if (type == short.class || type == Short.class) return integer.shortValueExact();
            if (type == byte.class || type == Byte.class) return integer.byteValueExact();
        }
        throw new OutputValidationException(path);
    }
}
