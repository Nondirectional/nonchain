package io.github.nondirectional.nonchain.document;

/** Host-defined budget, such as a token count. Return a deterministic, nonnegative value. */
@FunctionalInterface
public interface ContentMeasure {
    int measure(String text);
}
