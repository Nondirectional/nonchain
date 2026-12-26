package io.github.nondirectional.nonchain.model;

import java.lang.reflect.Array;
import java.lang.reflect.InvocationTargetException;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** Bind only the types approved by the host's record declaration. No input-directed class lookup. */
final class OutputBinding {
    private OutputBinding() {}

    static Object bind(OutputShape shape, Object input, String path) {
        return switch (shape) {
            case OutputShape.RecordType record -> record(record, input, path);
            case OutputShape.Sequence sequence -> sequence(sequence, input, path);
            case OutputShape.Scalar scalar -> scalar(scalar.type(), input, path);
        };
    }

    private static Object record(OutputShape.RecordType record, Object input, String path) {
        if (!(input instanceof Map<?, ?> object)) {
            throw new OutputValidationException(path);
        }
        var args = new Object[record.fields().size()];
        for (int index = 0; index < args.length; index++) {
            var field = record.fields().get(index);
            args[index] = bind(field.shape(), object.get(field.name()), path + "." + field.name());
        }
        if (object.size() != args.length) {
            throw new OutputValidationException(path);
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
        return List.copyOf(values);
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
