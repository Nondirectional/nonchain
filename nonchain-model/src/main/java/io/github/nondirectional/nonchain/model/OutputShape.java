package io.github.nondirectional.nonchain.model;

import java.lang.reflect.Constructor;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** The same field tree drives the wire schema and local validation. */
sealed interface OutputShape {
    Class<?> type();

    Map<String, Object> schema();

    record Scalar(Class<?> type, String jsonType) implements OutputShape {
        @Override
        public Map<String, Object> schema() {
            if (!type.isEnum()) {
                return Map.of("type", jsonType);
            }
            var names = Arrays.stream(type.getEnumConstants()).map(c -> ((Enum<?>) c).name()).toList();
            return Map.of("type", "string", "enum", names);
        }
    }

    /** A list, a tool set, or an array (including primitive arrays). */
    record Sequence(Class<?> type, OutputShape element) implements OutputShape {
        @Override
        public Map<String, Object> schema() {
            return Map.of("type", "array", "items", element.schema());
        }
    }

    record Dictionary(OutputShape element) implements OutputShape {
        @Override
        public Class<?> type() {
            return Map.class;
        }

        @Override
        public Map<String, Object> schema() {
            return Map.of("type", "object", "additionalProperties", element.schema());
        }
    }

    /** Restricted to values within a tool's explicitly declared Map<String, Object>. */
    record JsonValue() implements OutputShape {
        @Override
        public Class<?> type() {
            return Object.class;
        }

        @Override
        public Map<String, Object> schema() {
            return Map.of();
        }
    }

    record Maybe(OutputShape element) implements OutputShape {
        @Override
        public Class<?> type() {
            return Optional.class;
        }

        @Override
        public Map<String, Object> schema() {
            return Map.of("anyOf", List.of(element.schema(), Map.of("type", "null")));
        }
    }

    record Field(String name, OutputShape shape) {}

    record RecordType(Constructor<?> constructor, List<Field> fields) implements OutputShape {
        @Override
        public Class<?> type() {
            return constructor.getDeclaringClass();
        }

        @Override
        public Map<String, Object> schema() {
            var properties = new LinkedHashMap<String, Object>();
            for (var field : fields) {
                properties.put(field.name(), field.shape().schema());
            }
            var required = fields.stream().filter(f -> !(f.shape() instanceof Maybe)).map(Field::name).toList();
            return Map.of("type", "object", "properties", properties, "required", required, "additionalProperties", false);
        }
    }

    static OutputShape describe(Class<?> root) {
        return new Inspector(false).describe(root, 0);
    }

    static OutputShape toolParameters(Class<?> root) {
        return new Inspector(true).describe(root, 0);
    }

    /** Bound expansion even for acyclic records that repeat the same nested type many times. */
    final class Inspector {
        private final Set<Class<?>> stack = new HashSet<>();
        private final boolean tool;
        private int nodes;

        private Inspector(boolean tool) {
            this.tool = tool;
        }

        private OutputShape describe(Type type, int depth) {
            if (depth > 48 || ++nodes > 4096) {
                throw new IllegalArgumentException("Structured output type is too complex");
            }
            if (type instanceof ParameterizedType p) {
                var raw = p.getRawType();
                var args = p.getActualTypeArguments();
                if (raw == List.class || tool && raw == Set.class) {
                    return new Sequence((Class<?>) raw, describe(args[0], depth + 1));
                }
                if (tool && raw == Map.class && args[0] == String.class) {
                    return new Dictionary(args[1] == Object.class ? new JsonValue() : describe(args[1], depth + 1));
                }
                if (tool && raw == Optional.class) {
                    var element = describe(args[0], depth + 1);
                    if (element instanceof Maybe) {
                        throw unsupported();
                    }
                    return new Maybe(element);
                }
                throw unsupported();
            }
            if (type instanceof GenericArrayType array) {
                var element = describe(array.getGenericComponentType(), depth + 1);
                // Allocate the erased Java array only after validating its full generic element type.
                return new Sequence(element.type().arrayType(), element);
            }
            if (!(type instanceof Class<?> c) || c.getTypeParameters().length != 0) {
                throw unsupported();
            }
            if (c.isArray()) {
                return new Sequence(c, describe(c.getComponentType(), depth + 1));
            }
            if (c.isRecord()) {
                return recordShape(c, depth);
            }
            if (c == String.class || (c.isEnum() && c.getEnumConstants().length > 0)) {
                return new Scalar(c, "string");
            }
            if (c == boolean.class || c == Boolean.class) {
                return new Scalar(c, "boolean");
            }
            if (c == byte.class || c == Byte.class || c == short.class || c == Short.class
                    || c == int.class || c == Integer.class || c == long.class || c == Long.class
                    || c == BigInteger.class) {
                return new Scalar(c, "integer");
            }
            if (c == float.class || c == Float.class || c == double.class || c == Double.class
                    || c == BigDecimal.class) {
                return new Scalar(c, "number");
            }
            throw unsupported();
        }

        private RecordType recordShape(Class<?> type, int depth) {
            if (!stack.add(type)) {
                throw new IllegalArgumentException("Recursive structured output type");
            }
            try {
                var components = type.getRecordComponents();
                var fields = new ArrayList<Field>(components.length);
                for (var component : components) {
                    fields.add(new Field(component.getName(), describe(component.getGenericType(), depth + 1)));
                }
                var parameters = Arrays.stream(components).map(RecordComponent::getType).toArray(Class<?>[]::new);
                var constructor = type.getDeclaredConstructor(parameters);
                if (!constructor.trySetAccessible()) {
                    throw new IllegalArgumentException("Record constructor is not accessible");
                }
                return new RecordType(constructor, List.copyOf(fields));
            } catch (NoSuchMethodException | SecurityException inaccessible) {
                throw new IllegalArgumentException("Record constructor is not accessible");
            } finally {
                stack.remove(type);
            }
        }

        private static IllegalArgumentException unsupported() {
            return new IllegalArgumentException("Unsupported structured output field type");
        }
    }
}
