package io.github.nondirectional.nonchain.jdbc;

import com.mysql.cj.jdbc.MysqlDataSource;
import io.github.nondirectional.nonchain.agent.RunIdentity;
import io.github.nondirectional.nonchain.agent.SessionKey;
import org.h2.jdbcx.JdbcDataSource;
import org.postgresql.ds.PGSimpleDataSource;

import javax.sql.DataSource;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/** No external connections unless explicitly selected by the integration script. */
final class JdbcFixture {
    private final String engine = System.getProperty("nonchain.test.jdbc", "h2");
    final JdbcDialect dialect = engine.equals("postgres") ? JdbcDialect.POSTGRESQL : JdbcDialect.MYSQL;
    final DataSource source = dataSource();
    final JdbcStores stores = reopen();
    final SessionKey key = new SessionKey(new RunIdentity("a:b", "c"), "agent", UUID.randomUUID().toString());

    JdbcFixture() {
        stores.createTables();
    }

    JdbcStores reopen() {
        return new JdbcStores(source, dialect);
    }

    List<SessionKey> scopes() {
        var id = key.sessionId();
        return List.of(key,
                new SessionKey(new RunIdentity("A:b", "c"), "agent", id),
                new SessionKey(new RunIdentity("a:b", "c "), "agent", id),
                new SessionKey(new RunIdentity("a", "b:c"), "agent", id),
                new SessionKey(key.identity(), "Agent", id),
                new SessionKey(key.identity(), "agent", id + " "),
                new SessionKey(key.identity(), "agent", id + "\u0000🌍"),
                new SessionKey(key.identity(), "agent", id + "\uD800"),
                new SessionKey(key.identity(), "agent", id + "?"));
    }

    private DataSource dataSource() {
        if (engine.equals("h2")) {
            var h2 = new JdbcDataSource();
            h2.setURL("jdbc:h2:mem:nonchain;MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1;LOCK_TIMEOUT=10000");
            return h2;
        }
        int port = Integer.parseInt(System.getProperty("nonchain.test.port"));
        var password = Objects.requireNonNull(System.getenv("NONCHAIN_TEST_JDBC_PASSWORD"));
        var endpoint = "127.0.0.1:" + port + "/nonchain_it";
        return switch (engine) {
            case "mysql" -> {
                var mysql = new MysqlDataSource();
                mysql.setUrl("jdbc:mysql://" + endpoint + "?sslMode=DISABLED&allowPublicKeyRetrieval=true");
                mysql.setUser("nonchain_it");
                mysql.setPassword(password);
                yield mysql;
            }
            case "postgres" -> {
                var postgres = new PGSimpleDataSource();
                postgres.setUrl("jdbc:postgresql://" + endpoint + "?sslmode=disable");
                postgres.setUser("nonchain_it");
                postgres.setPassword(password);
                yield postgres;
            }
            default -> throw new IllegalArgumentException("Unknown test engine");
        };
    }
}
