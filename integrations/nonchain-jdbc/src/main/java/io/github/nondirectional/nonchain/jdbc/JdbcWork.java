package io.github.nondirectional.nonchain.jdbc;

import java.sql.SQLException;
import java.util.Objects;

/** Execute one JDBC operation and release its resource without exposing driver exceptions. */
@FunctionalInterface
interface JdbcWork<R extends AutoCloseable, T> {
    T execute(R resource) throws SQLException;

    static <R extends AutoCloseable, T> T use(R resource, JdbcWork<R, T> work) throws SQLException {
        Objects.requireNonNull(resource);
        T result;
        try {
            result = work.execute(resource);
        } catch (Throwable primary) {
            close(resource, primary);
            throw primary;
        }
        close(resource, null);
        return result;
    }

    // A driver may disable suppression or reuse an exception. Decide precedence before leaving close().
    private static void close(AutoCloseable resource, Throwable primary) {
        try {
            resource.close();
        } catch (Throwable failure) {
            propagateFatal(primary);
            propagateFatal(failure);
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            if (primary == null) {
                throw new JdbcException();
            }
        }
    }

    @SuppressWarnings("removal")
    static void propagateFatal(Throwable failure) {
        if (failure instanceof VirtualMachineError fatal) {
            throw fatal;
        }
        if (failure instanceof ThreadDeath fatal) {
            throw fatal;
        }
    }
}
