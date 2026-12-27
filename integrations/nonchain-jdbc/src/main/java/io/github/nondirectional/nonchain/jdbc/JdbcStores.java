package io.github.nondirectional.nonchain.jdbc;

import io.github.nondirectional.nonchain.agent.EncodedSessionStore;
import io.github.nondirectional.nonchain.agent.EncodedTraceStore;
import io.github.nondirectional.nonchain.agent.Session;
import io.github.nondirectional.nonchain.agent.SessionConflictException;
import io.github.nondirectional.nonchain.agent.SessionKey;
import io.github.nondirectional.nonchain.agent.SessionStore;
import io.github.nondirectional.nonchain.agent.TraceStore;

import javax.sql.DataSource;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Optional;

import static io.github.nondirectional.nonchain.jdbc.JdbcWork.use;

/**
 * Thread-safe stores for one host-managed data source. Each operation requires a fresh, independent
 * auto-commit connection. The host owns the data source and controls schema creation and retention.
 */
public final class JdbcStores {
    private final DataSource source;
    private final JdbcDialect dialect;
    private final SessionStore sessions = new Sessions();
    private final TraceStore traces = new Traces();

    public JdbcStores(DataSource source, JdbcDialect dialect) {
        this.source = Objects.requireNonNull(source, "source");
        this.dialect = Objects.requireNonNull(dialect, "dialect");
    }

    /** Create missing tables in the current schema. Run during deployment before using the stores. */
    public void createTables() {
        transaction(connection -> {
            use(connection.createStatement(), statement -> {
                statement.execute(dialect.owners());
                statement.execute(dialect.batches());
                statement.execute(dialect.traces());
                return null;
            });
            return null;
        });
    }

    public SessionStore sessions() {
        return sessions;
    }

    public TraceStore traces() {
        return traces;
    }

    /** Delete only the transcript. Advance the version even for an empty session. */
    public long clear(SessionKey key, long expectedVersion) {
        return update(key, expectedVersion, null);
    }

    private final class Sessions extends EncodedSessionStore {
        @Override
        public Session load(SessionKey key) {
            var scope = new Scope(key);
            return transaction(connection -> {
                // The owner and all batches must come from the same statement snapshot.
                return use(connection.prepareStatement("""
                        SELECT s.scope_key, s.revision, s.cleared, b.revision, b.payload
                        FROM nonchain_session_v1 s LEFT JOIN nonchain_batch_v1 b ON s.scope_id = b.scope_id
                        WHERE s.scope_id = ? ORDER BY b.revision"""), query -> {
                    query.setString(1, scope.id);
                    return use(query.executeQuery(), rows -> {
                        if (!rows.next()) {
                            return Session.empty(key);
                        }
                        scope.verify(rows.getBytes(1));
                        long version = rows.getLong(2);
                        long cursor = rows.getLong(3);
                        var batches = new ArrayList<String>();
                        if (cursor < 0 || cursor > version) {
                            throw new JdbcException();
                        }
                        do {
                            long revision = rows.getLong(4);
                            if (rows.wasNull()) {
                                break;
                            }
                            if (cursor == version || revision != cursor + 1) {
                                throw new JdbcException();
                            }
                            cursor = revision;
                            batches.add(decode(rows.getBytes(5)));
                        } while (rows.next());
                        if (cursor != version) {
                            throw new JdbcException();
                        }
                        return snapshot(key, version, batches);
                    });
                });
            });
        }

        @Override
        protected long appendBatch(SessionKey key, long expectedVersion, String batch) {
            return update(key, expectedVersion, batch);
        }
    }

    private long update(SessionKey key, long expected, String batch) {
        var scope = new Scope(key);
        if (expected < 0) {
            throw new IllegalArgumentException("Session version must be nonnegative");
        }
        return transaction(connection -> {
            if (scope.lock(connection, dialect) != expected) {
                throw new StaleVersion();
            }
            long next = Math.incrementExact(expected);
            if (batch == null) {
                use(connection.prepareStatement("DELETE FROM nonchain_batch_v1 WHERE scope_id = ?"), delete -> {
                    delete.setString(1, scope.id);
                    delete.executeUpdate();
                    return null;
                });
            } else {
                use(connection.prepareStatement("""
                        INSERT INTO nonchain_batch_v1 (scope_id, revision, payload) VALUES (?, ?, ?)"""), insert -> {
                    insert.setString(1, scope.id);
                    insert.setLong(2, next);
                    insert.setBytes(3, batch.getBytes(StandardCharsets.UTF_8));
                    requireOne(insert.executeUpdate());
                    return null;
                });
            }
            String sql = batch == null
                    ? "UPDATE nonchain_session_v1 SET revision = ?, cleared = ? WHERE scope_id = ?"
                    : "UPDATE nonchain_session_v1 SET revision = ? WHERE scope_id = ?";
            use(connection.prepareStatement(sql), statement -> {
                statement.setLong(1, next);
                if (batch == null) {
                    statement.setLong(2, next);
                }
                statement.setString(batch == null ? 3 : 2, scope.id);
                requireOne(statement.executeUpdate());
                return null;
            });
            return next;
        });
    }

    private static String decode(byte[] bytes) {
        try {
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        } catch (CharacterCodingException invalid) {
            throw new JdbcException();
        }
    }

    private static void requireOne(int count) {
        if (count != 1) {
            throw new JdbcException();
        }
    }

    private static final class StaleVersion extends RuntimeException {
        private static final long serialVersionUID = 1L;
    }

    private <T> T transaction(JdbcWork<Connection, T> operation) {
        try {
            return use(source.getConnection(), connection -> inTransaction(connection, operation));
        } catch (Throwable failure) {
            JdbcWork.propagateFatal(failure);
            if (failure instanceof StaleVersion) {
                throw new SessionConflictException();
            }
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            throw new JdbcException();
        }
    }

    private static <T> T inTransaction(Connection connection, JdbcWork<Connection, T> operation)
            throws SQLException {
        if (!connection.getAutoCommit()) {
            throw new JdbcException();
        }
        int isolation = connection.getTransactionIsolation();
        connection.setAutoCommit(false);
        T value;
        try {
            if (isolation != Connection.TRANSACTION_READ_COMMITTED) {
                connection.setTransactionIsolation(Connection.TRANSACTION_READ_COMMITTED);
            }
            value = operation.execute(connection);
            connection.commit();
        } catch (Throwable failure) {
            // Never enable auto-commit after a failed rollback. That could commit pending changes.
            try {
                connection.rollback();
                restore(connection, isolation);
            } finally {
                JdbcWork.propagateFatal(failure);
            }
            throw failure;
        }
        restore(connection, isolation);
        return value;
    }

    private static void restore(Connection connection, int isolation) throws SQLException {
        connection.setAutoCommit(true);
        if (isolation != Connection.TRANSACTION_READ_COMMITTED) {
            connection.setTransactionIsolation(isolation);
        }
    }

    private final class Traces extends EncodedTraceStore {
        @Override
        protected void write(SessionKey owner, String runId, String json) {
            var scope = new Scope(owner);
            transaction(connection -> {
                scope.lock(connection, dialect);
                use(connection.prepareStatement("""
                        DELETE FROM nonchain_trace_v1 WHERE scope_id = ? AND run_id = ?"""), delete -> {
                    delete.setString(1, scope.id);
                    delete.setString(2, runId);
                    delete.executeUpdate();
                    return null;
                });
                use(connection.prepareStatement("""
                        INSERT INTO nonchain_trace_v1 (scope_id, run_id, payload) VALUES (?, ?, ?)"""), insert -> {
                    insert.setString(1, scope.id);
                    insert.setString(2, runId);
                    insert.setBytes(3, json.getBytes(StandardCharsets.UTF_8));
                    requireOne(insert.executeUpdate());
                    return null;
                });
                return null;
            });
        }

        @Override
        protected Optional<String> read(SessionKey owner, String runId) {
            var scope = new Scope(owner);
            return transaction(connection -> {
                return use(connection.prepareStatement("""
                        SELECT s.scope_key, t.payload FROM nonchain_session_v1 s
                        JOIN nonchain_trace_v1 t ON s.scope_id = t.scope_id
                        WHERE s.scope_id = ? AND t.run_id = ?"""), query -> {
                    query.setString(1, scope.id);
                    query.setString(2, runId);
                    return use(query.executeQuery(), rows -> {
                        if (!rows.next()) {
                            return Optional.empty();
                        }
                        scope.verify(rows.getBytes(1));
                        return Optional.of(decode(rows.getBytes(2)));
                    });
                });
            });
        }
    }
}
