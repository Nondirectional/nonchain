package io.github.nondirectional.nonchain.jdbc;

import io.github.nondirectional.nonchain.agent.SessionKey;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.sql.Connection;
import java.sql.SQLException;
import java.util.Arrays;
import java.util.HexFormat;
import java.util.Objects;

import static io.github.nondirectional.nonchain.jdbc.JdbcWork.use;

/** Use a bounded index key, but always check the complete original identity before accessing data. */
final class Scope {
    final String id;
    private final byte[] fields;

    Scope(SessionKey key) {
        Objects.requireNonNull(key, "session key");
        var bytes = new ByteArrayOutputStream();
        var identity = key.identity();
        try (var out = new DataOutputStream(bytes)) {
            for (var field : new String[] {identity.tenantId(), identity.userId(), key.agentId(), key.sessionId()}) {
                out.writeInt(field.length());
                out.writeChars(field);
            }
            fields = bytes.toByteArray();
            id = HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(fields));
        } catch (NoSuchAlgorithmException | IOException unavailable) {
            throw new JdbcException();
        }
    }

    void verify(byte[] stored) {
        if (!Arrays.equals(fields, stored)) {
            throw new JdbcException();
        }
    }

    /** Serialize all writers, including two first appends racing to create the same session. */
    long lock(Connection connection, JdbcDialect dialect) throws SQLException {
        use(connection.prepareStatement(dialect.acquire()), insert -> {
            insert.setString(1, id);
            insert.setBytes(2, fields);
            insert.executeUpdate();
            return null;
        });
        return use(connection.prepareStatement("""
                SELECT scope_key, revision, cleared FROM nonchain_session_v1 WHERE scope_id = ? FOR UPDATE"""), lock -> {
            lock.setString(1, id);
            return use(lock.executeQuery(), row -> {
                if (!row.next()) {
                    throw new JdbcException();
                }
                verify(row.getBytes(1));
                long revision = row.getLong(2);
                long cleared = row.getLong(3);
                if (cleared < 0 || cleared > revision) {
                    throw new JdbcException();
                }
                return revision;
            });
        });
    }
}
