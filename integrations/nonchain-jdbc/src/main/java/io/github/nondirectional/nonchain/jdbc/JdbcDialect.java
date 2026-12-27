package io.github.nondirectional.nonchain.jdbc;

/** SQL differences for the supported databases. Drivers are supplied by the host. */
public enum JdbcDialect {
    MYSQL("LONGBLOB", " ENGINE=InnoDB", "ON DUPLICATE KEY UPDATE scope_id = scope_id"),
    POSTGRESQL("BYTEA", "", "ON CONFLICT (scope_id) DO NOTHING");

    private final String binary;
    private final String engine;
    private final String onConflict;

    JdbcDialect(String binary, String engine, String onConflict) {
        this.binary = binary;
        this.engine = engine;
        this.onConflict = onConflict;
    }

    String owners() {
        return """
                CREATE TABLE IF NOT EXISTS nonchain_session_v1 (
                    scope_id CHAR(64) PRIMARY KEY, scope_key %s NOT NULL,
                    revision BIGINT NOT NULL, cleared BIGINT NOT NULL
                )%s""".formatted(binary, engine);
    }

    String batches() {
        return """
                CREATE TABLE IF NOT EXISTS nonchain_batch_v1 (
                    scope_id CHAR(64) NOT NULL, revision BIGINT NOT NULL, payload %s NOT NULL,
                    PRIMARY KEY (scope_id, revision),
                    FOREIGN KEY (scope_id) REFERENCES nonchain_session_v1 (scope_id)
                )%s""".formatted(binary, engine);
    }

    String traces() {
        return """
                CREATE TABLE IF NOT EXISTS nonchain_trace_v1 (
                    scope_id CHAR(64) NOT NULL, run_id CHAR(36) NOT NULL, payload %s NOT NULL,
                    PRIMARY KEY (scope_id, run_id),
                    FOREIGN KEY (scope_id) REFERENCES nonchain_session_v1 (scope_id)
                )%s""".formatted(binary, engine);
    }

    String acquire() {
        return """
                INSERT INTO nonchain_session_v1 (scope_id, scope_key, revision, cleared)
                VALUES (?, ?, 0, 0)
                """ + onConflict;
    }
}
