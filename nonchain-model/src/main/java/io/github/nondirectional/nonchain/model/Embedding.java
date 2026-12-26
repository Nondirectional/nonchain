package io.github.nondirectional.nonchain.model;

import java.util.Arrays;

/** An immutable, nonempty vector of finite values. */
public final class Embedding {
    private final float[] values;

    private Embedding(float[] values) {
        if (values.length == 0) {
            throw new IllegalArgumentException("An embedding must have at least one dimension");
        }
        this.values = values.clone();
        for (float value : this.values) {
            if (!Float.isFinite(value)) {
                throw new IllegalArgumentException("Embedding values must be finite");
            }
        }
    }

    public static Embedding of(float... values) {
        return new Embedding(values);
    }

    public int dimensions() {
        return values.length;
    }

    public float value(int index) {
        return values[index];
    }

    public float[] toArray() {
        return values.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof Embedding embedding && Arrays.equals(values, embedding.values);
    }

    @Override
    public int hashCode() {
        return Arrays.hashCode(values);
    }
}
