package io.github.nondirectional.nonchain.model;

import java.util.Objects;

public record TextPart(String value) implements ContentPart {
    public TextPart {
        Objects.requireNonNull(value, "value");
    }

    @Override
    public String toString() {
        return "TextPart[length=" + value.length() + "]";
    }
}
