package io.github.nondirectional.nonchain.model;

import java.io.Serial;

/** The JSON value could not be mapped to the declared record. The response itself is never attached. */
public final class OutputValidationException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    private final String path;

    OutputValidationException(String path) {
        super("Output does not match the declared type at " + path, null, false, true);
        this.path = path;
    }

    /** Uses only declared field names and array indices. Unknown keys identify their enclosing object. */
    public String path() {
        return path;
    }
}
