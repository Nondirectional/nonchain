package io.github.nondirectional.nonchain.model;

import java.io.Serial;

/** The response was not a single, well-formed JSON value within the parser limits. */
public final class OutputParseException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    OutputParseException() {
        super("Expected one valid JSON value", null, false, true);
    }
}
