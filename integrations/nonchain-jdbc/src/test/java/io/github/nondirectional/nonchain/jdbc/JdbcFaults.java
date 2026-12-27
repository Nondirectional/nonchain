package io.github.nondirectional.nonchain.jdbc;

import javax.sql.DataSource;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;

/** Exercise the real driver up to the chosen fault, including uncertain outcomes after a successful commit. */
final class JdbcFaults {
    enum Fail {
        BEFORE_COMMIT, AFTER_COMMIT, ROLLBACK, CLOSE, BORROW, MANUAL, NONE,
        BORROW_ERROR, COMMIT_ERROR, ROLLBACK_ERROR, CLOSE_ERROR, FATAL, FATAL_ON_CLOSE, NO_SUPPRESSION, SAME_FATAL,
        STATEMENT_CLOSE, RESULT_CLOSE
    }

    private static final class NoSuppression extends RuntimeException {
        private static final long serialVersionUID = 1L;

        NoSuppression() {
            super("secret", null, false, false);
        }
    }

    private final Fail fail;
    final JdbcStores stores;
    final StackOverflowError fatal = new StackOverflowError("fatal");
    int commits;
    int rollbacks;
    int closes;
    boolean restored;

    JdbcFaults(JdbcFixture db, Fail fail) {
        this.fail = fail;
        DataSource wrapped = (DataSource) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {DataSource.class}, (proxy, method, args) -> {
                    if (!method.getName().equals("getConnection")) {
                        return invoke(db.source, method, args);
                    }
                    if (fail == Fail.BORROW) {
                        throw failure();
                    }
                    if (fail == Fail.BORROW_ERROR) {
                        throw new java.io.IOError(failure());
                    }
                    return instrument(db.source.getConnection());
                });
        stores = new JdbcStores(wrapped, db.dialect);
    }

    private Connection instrument(Connection connection) throws SQLException {
        if (fail == Fail.MANUAL) {
            connection.setAutoCommit(false);
        }
        int isolation = connection.getTransactionIsolation();
        return (Connection) Proxy.newProxyInstance(getClass().getClassLoader(),
                new Class<?>[] {Connection.class}, (proxy, method, args) -> {
                    var name = method.getName();
                    switch (name) {
                        case "commit" -> {
                            commits++;
                            if (fail == Fail.NO_SUPPRESSION) {
                                throw new NoSuppression();
                            }
                            if (fail == Fail.FATAL || fail == Fail.SAME_FATAL) {
                                throw fatal;
                            }
                            if (fail == Fail.COMMIT_ERROR) {
                                throw new AssertionError("secret");
                            }
                            if (fail == Fail.BEFORE_COMMIT || fail == Fail.ROLLBACK || fail == Fail.ROLLBACK_ERROR
                                    || fail == Fail.FATAL_ON_CLOSE) {
                                throw failure();
                            }
                        }
                        case "rollback" -> rollbacks++;
                        case "close" -> {
                            closes++;
                            restored = connection.getAutoCommit() && isolation == connection.getTransactionIsolation();
                        }
                    }
                    var value = invoke(connection, method, args);
                    if (value instanceof PreparedStatement statement
                            && (fail == Fail.STATEMENT_CLOSE || fail == Fail.RESULT_CLOSE)) {
                        return failOnRead(statement, PreparedStatement.class);
                    }
                    if (name.equals("close") && (fail == Fail.FATAL_ON_CLOSE
                            || fail == Fail.NO_SUPPRESSION || fail == Fail.SAME_FATAL)) {
                        throw fatal;
                    }
                    if ((name.equals("rollback") && fail == Fail.ROLLBACK_ERROR)
                            || (name.equals("close") && fail == Fail.CLOSE_ERROR)) {
                        throw new java.io.IOError(failure());
                    }
                    if ((name.equals("commit") && fail == Fail.AFTER_COMMIT)
                            || (name.equals("rollback") && fail == Fail.ROLLBACK)
                            || (name.equals("close") && fail == Fail.CLOSE)) {
                        throw failure();
                    }
                    return value;
                });
    }

    private Object failOnRead(Object resource, Class<?> type) {
        boolean target = type == ResultSet.class || fail == Fail.STATEMENT_CLOSE;
        return Proxy.newProxyInstance(getClass().getClassLoader(), new Class<?>[] {type},
                (proxy, method, args) -> {
                    var name = method.getName();
                    if (target && (name.equals("executeQuery") || name.equals("next"))) {
                        throw new NoSuppression();
                    }
                    var value = invoke(resource, method, args);
                    if (target && name.equals("close")) {
                        throw fatal;
                    }
                    return value instanceof ResultSet ? failOnRead(value, ResultSet.class) : value;
                });
    }

    private static SQLException failure() {
        return new SQLException("secret:jdbc://customer/query", "23505");
    }

    private static Object invoke(Object target, Method method, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException failure) {
            throw failure.getCause();
        }
    }
}
