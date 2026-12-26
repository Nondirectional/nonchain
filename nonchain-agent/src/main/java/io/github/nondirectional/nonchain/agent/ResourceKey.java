package io.github.nondirectional.nonchain.agent;

import java.util.Objects;

/**
 * A host capability. Only the original key identifies a binding, even if a name and a type are reused.
 * The name is a label for the author and is neither retained nor used for lookup.
 */
public final class ResourceKey<T> {
    private final Class<T> type;

    private ResourceKey(Class<T> type) {
        this.type = Objects.requireNonNull(type, "resource type");
        if (type.isPrimitive()) {
            throw new IllegalArgumentException("Resources require a reference type");
        }
    }

    public static <T> ResourceKey<T> of(String name, Class<T> type) {
        if (name == null || name.isBlank()) {
            throw new IllegalArgumentException("Resource name is required");
        }
        return new ResourceKey<>(type);
    }

    T checked(Object value) {
        if (!type.isInstance(value)) {
            throw new IllegalArgumentException("Invalid resource binding");
        }
        return type.cast(value);
    }

    @Override
    public String toString() {
        return "ResourceKey[redacted]";
    }
}
