package io.github.nondirectional.nonchain.jdbc;

/** A database operation failed or stored data was invalid. A write may already have committed. */
public final class JdbcException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    JdbcException() {
        super("JDBC store operation failed");
    }
}
