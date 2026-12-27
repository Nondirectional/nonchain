package io.github.nondirectional.nonchain.rag;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * A bounded immutable predicate over the scalar fields of an index entry.
 * Missing keys satisfy NE. Numeric comparisons use decimal representations,
 * and strings use unsigned UTF-8 order, including supplementary code points.
 */
public final class MetadataFilter {
    public enum Type { CONDITION, AND, OR, NOT }
    public enum Operator { EQ, NE, GT, GTE, LT, LTE, IN, EXISTS }

    private static final int MAX_DEPTH = 32;
    private static final int MAX_CLAUSES = 1024;

    private final Type type;
    private final String key;
    private final Operator operator;
    private final Object value;
    private final List<MetadataFilter> children;
    private final int depth;
    private final int clauses;

    private MetadataFilter(Type type, String key, Operator operator, Object value, List<MetadataFilter> children) {
        this.type = type;
        this.key = key;
        this.operator = operator;
        this.value = value;
        this.children = children;
        int height = 1;
        int count = value instanceof List<?> choices ? choices.size() : 1;
        for (var child : children) {
            height = Math.max(height, child.depth + 1);
            count += child.clauses;
            if (height > MAX_DEPTH || count > MAX_CLAUSES) {
                throw new IllegalArgumentException("Metadata filter too large");
            }
        }
        depth = height;
        clauses = count;
    }

    public static MetadataFilter condition(String key, Operator operator, Object value) {
        if (key == null || operator == null) {
            throw new IllegalArgumentException("A field and operator are required");
        }
        RagValues.requireText(key, "field");
        switch (operator) {
            case EXISTS -> {
                if (value != null) {
                    throw new IllegalArgumentException("EXISTS takes no value");
                }
            }
            case IN -> {
                if (!(value instanceof List<?> input)) {
                    throw new IllegalArgumentException("IN requires a list");
                }
                var copy = new ArrayList<>();
                for (var candidate : input) {
                    RagValues.requireScalar(candidate);
                    if (copy.size() == MAX_CLAUSES) {
                        throw new IllegalArgumentException("Too many alternatives");
                    }
                    copy.add(candidate);
                }
                if (copy.isEmpty()) {
                    throw new IllegalArgumentException("Empty alternatives");
                }
                value = List.copyOf(copy);
            }
            default -> {
                RagValues.requireScalar(value);
                if (value instanceof Boolean && operator != Operator.EQ && operator != Operator.NE) {
                    throw new IllegalArgumentException("Boolean fields cannot be ordered");
                }
            }
        }
        return new MetadataFilter(Type.CONDITION, key, operator, value, List.of());
    }

    public static MetadataFilter and(List<MetadataFilter> filters) {
        return group(Type.AND, filters);
    }

    public static MetadataFilter or(List<MetadataFilter> filters) {
        return group(Type.OR, filters);
    }

    public static MetadataFilter not(MetadataFilter filter) {
        if (filter == null) {
            throw new IllegalArgumentException("Missing negated condition");
        }
        return group(Type.NOT, List.of(filter));
    }

    private static MetadataFilter group(Type type, List<MetadataFilter> filters) {
        if (filters == null) {
            throw new IllegalArgumentException("Missing filter group");
        }
        var snapshot = List.copyOf(filters);
        if (snapshot.isEmpty()) {
            throw new IllegalArgumentException("Empty filter group");
        }
        return new MetadataFilter(type, null, null, null, snapshot);
    }

    public Type type() { return type; }
    public String key() { return key; }
    public Operator operator() { return operator; }
    public Object value() { return value; }
    public List<MetadataFilter> children() { return children; }

    public boolean test(Map<String, Object> metadata) {
        Objects.requireNonNull(metadata, "metadata");
        return switch (type) {
            case CONDITION -> matches(metadata.get(key));
            case AND -> children.stream().allMatch(child -> child.test(metadata));
            case OR -> children.stream().anyMatch(child -> child.test(metadata));
            case NOT -> !children.getFirst().test(metadata);
        };
    }

    private boolean matches(Object actual) {
        if (actual == null) {
            return operator == Operator.NE;
        }
        RagValues.requireScalar(actual);
        return switch (operator) {
            case EXISTS -> true;
            case IN -> ((List<?>) value).stream().anyMatch(option -> equivalent(actual, option));
            case EQ -> equivalent(actual, value);
            case NE -> !equivalent(actual, value);
            default -> {
                int order;
                if (actual instanceof Number left && value instanceof Number right) {
                    order = compare(left, right);
                } else if (actual instanceof String left && value instanceof String right) {
                    order = Arrays.compareUnsigned(left.getBytes(StandardCharsets.UTF_8),
                            right.getBytes(StandardCharsets.UTF_8));
                } else {
                    yield false;
                }
                yield switch (operator) {
                    case GT -> order > 0;
                    case GTE -> order >= 0;
                    case LT -> order < 0;
                    case LTE -> order <= 0;
                    default -> throw new IllegalStateException("Unexpected range operator");
                };
            }
        };
    }

    private static boolean equivalent(Object actual, Object expected) {
        if (actual instanceof Number left && expected instanceof Number right) {
            return compare(left, right) == 0;
        }
        return actual.equals(expected);
    }

    private static int compare(Number left, Number right) {
        return new BigDecimal(left.toString()).compareTo(new BigDecimal(right.toString()));
    }

    @Override
    public String toString() {
        return "MetadataFilter[type=" + type + "]";
    }
}
