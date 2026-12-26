package io.github.nondirectional.nonchain.core;

import java.util.Objects;
import java.util.UUID;

/** Opaque identity of one execution. Its lifetime and uniqueness do not depend on tracing. */
public record RunId(UUID value) {
    public RunId {
        Objects.requireNonNull(value, "value");
    }

    public static RunId create() {
        return new RunId(UUID.randomUUID());
    }

    public static RunId parse(String value) {
        if (value != null && value.length() == 36) {
            try {
                var id = UUID.fromString(value);
                if (id.toString().equalsIgnoreCase(value)) {
                    return new RunId(id);
                }
            } catch (IllegalArgumentException invalid) {
                // Never echo an untrusted identifier in a public diagnostic.
            }
        }
        throw new IllegalArgumentException("Expected a canonical UUID");
    }

    @Override
    public String toString() {
        return value.toString();
    }
}
