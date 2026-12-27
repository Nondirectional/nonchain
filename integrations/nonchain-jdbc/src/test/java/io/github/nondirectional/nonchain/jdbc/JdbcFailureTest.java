package io.github.nondirectional.nonchain.jdbc;

import io.github.nondirectional.nonchain.agent.Session;
import io.github.nondirectional.nonchain.agent.SessionConflictException;
import io.github.nondirectional.nonchain.agent.TraceCodec;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.function.Executable;

import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.List;

import static io.github.nondirectional.nonchain.jdbc.JdbcFaults.Fail;
import static io.github.nondirectional.nonchain.jdbc.TraceStoreContractTest.trace;
import static org.junit.jupiter.api.Assertions.*;

class JdbcFailureTest {
    private final JdbcFixture db = new JdbcFixture();
    private final List<Message> entries = List.of(Message.user("secret"), Message.assistant("first"));

    @Test
    void failedCommitRollsBackBatchVersionClearAndTraceReplacement() {
        var faults = new JdbcFaults(db, Fail.BEFORE_COMMIT);
        var store = faults.stores.sessions();
        unavailable(() -> store.append(db.key, 0, entries));
        assertEquals(Session.empty(db.key), db.stores.sessions().load(db.key));
        db.stores.sessions().append(db.key, 0, entries);
        var before = db.stores.sessions().load(db.key);
        unavailable(() -> store.append(db.key, 1, entries));
        unavailable(() -> faults.stores.clear(db.key, 1));
        assertEquals(before, db.stores.sessions().load(db.key));
        var prior = trace(RunId.create(), "prior");
        db.stores.traces().save(db.key, prior);
        unavailable(() -> faults.stores.traces().save(db.key, trace(prior.runId(), "later")));
        assertEquals(prior, db.stores.traces().find(db.key, prior.runId()).orElseThrow());
        assertEquals(4, faults.commits);
        assertEquals(4, faults.rollbacks);
        assertEquals(4, faults.closes);
        assertTrue(faults.restored);
    }

    @Test
    void lostCommitReceiptDoesNotReplayOrClaimAVersionConflict() {
        var faults = new JdbcFaults(db, Fail.AFTER_COMMIT);
        unavailable(() -> faults.stores.sessions().append(db.key, 0, entries));
        assertEquals(1, faults.commits);
        assertEquals(1, faults.closes);
        var persisted = db.stores.sessions().load(db.key);
        assertEquals(1, persisted.version());
        assertEquals(entries, persisted.transcript().entries());
        assertThrows(SessionConflictException.class, () -> db.stores.sessions().append(db.key, 0, entries));
    }

    @Test
    void driverCausesAndSuppressedErrorsAreNotPublic() {
        var borrow = new JdbcFaults(db, Fail.BORROW);
        unavailable(() -> borrow.stores.sessions().load(db.key));
        unavailable(borrow.stores::createTables);
        var rollback = new JdbcFaults(db, Fail.ROLLBACK);
        unavailable(() -> rollback.stores.sessions().append(db.key, 0, entries));
        assertEquals(1, rollback.rollbacks);
        assertFalse(rollback.restored);
        var closing = new JdbcFaults(db, Fail.CLOSE);
        unavailable(() -> closing.stores.sessions().append(db.key, 0, entries));
        assertEquals(1, db.stores.sessions().load(db.key).version());
        var conflict = assertThrows(SessionConflictException.class, () -> closing.stores.clear(db.key, 0));
        assertEquals(0, conflict.getSuppressed().length);
        assertNull(conflict.getCause());
        assertEquals(1, closing.commits);
        assertEquals(2, closing.closes);
    }

    @Test
    void sanitizeNonfatalDriverErrorsEvenDuringCleanup() {
        for (var fault : List.of(Fail.BORROW_ERROR, Fail.COMMIT_ERROR, Fail.ROLLBACK_ERROR, Fail.CLOSE_ERROR)) {
            var driver = new JdbcFaults(db, fault);
            unavailable(() -> driver.stores.sessions().load(db.key));
        }
        var fatal = new JdbcFaults(db, Fail.FATAL);
        assertThrows(StackOverflowError.class, () -> fatal.stores.sessions().load(db.key));
        assertEquals(1, fatal.rollbacks);
        assertEquals(1, fatal.closes);
    }

    @Test
    void fatalCloseIsNotHiddenByCommitFailureOrVersionConflict() {
        var driver = new JdbcFaults(db, Fail.FATAL_ON_CLOSE);
        assertSame(driver.fatal, assertThrows(StackOverflowError.class, () -> driver.stores.sessions().load(db.key)));
        assertSame(driver.fatal, assertThrows(StackOverflowError.class, () -> driver.stores.clear(db.key, 1)));
        assertEquals(2, driver.closes);
    }

    @Test
    void fatalCloseDoesNotDependOnThrowableSuppression() {
        for (var mode : List.of(Fail.NO_SUPPRESSION, Fail.SAME_FATAL, Fail.STATEMENT_CLOSE, Fail.RESULT_CLOSE)) {
            var driver = new JdbcFaults(db, mode);
            assertSame(driver.fatal, assertThrows(StackOverflowError.class,
                    () -> driver.stores.sessions().load(db.key)));
            assertEquals(1, driver.rollbacks);
            assertEquals(1, driver.closes);
        }
    }

    @Test
    void refusesToTakeOverAManualTransaction() {
        var borrowed = new JdbcFaults(db, Fail.MANUAL);
        unavailable(() -> borrowed.stores.sessions().append(db.key, 0, entries));
        assertEquals(0, borrowed.commits);
        assertEquals(0, borrowed.rollbacks);
        assertEquals(1, borrowed.closes);
        assertEquals(Session.empty(db.key), db.stores.sessions().load(db.key));
    }

    @Test
    void connectionsReturnToThePoolAfterSuccessAndAfterStaleWrites() {
        var borrowed = new JdbcFaults(db, Fail.NONE);
        borrowed.stores.sessions().append(db.key, 0, entries);
        assertTrue(borrowed.restored);
        assertThrows(SessionConflictException.class, () -> borrowed.stores.clear(db.key, 0));
        assertTrue(borrowed.restored);
        assertEquals(2, borrowed.closes);
    }

    @Test
    void gapsAndMalformedOrEmptyBatchesNeverBecomeAValidSnapshot() throws Exception {
        var store = db.stores.sessions();
        store.append(db.key, 0, entries);
        store.append(db.key, 1, entries);
        var scope = new Scope(db.key);
        for (var bytes : List.of(new byte[] {(byte) 0xff}, "secret".getBytes(StandardCharsets.UTF_8),
                "{\"version\":1,\"entries\":[]}".getBytes(StandardCharsets.UTF_8))) {
            mutate("UPDATE nonchain_batch_v1 SET payload = ? WHERE scope_id = ? AND revision = 1", bytes, scope.id);
            unavailable(() -> store.load(db.key));
        }
        mutate("DELETE FROM nonchain_batch_v1 WHERE scope_id = ? AND revision = 1", null, scope.id);
        unavailable(() -> store.load(db.key));
        mutate("DELETE FROM nonchain_batch_v1 WHERE scope_id = ? AND revision = 2", null, scope.id);
        unavailable(() -> store.load(db.key));
    }

    @Test
    void indexHitWithMismatchedIdentityBlocksEveryReadAndWrite() throws Exception {
        var id = RunId.create();
        var owner = new Scope(db.key);
        var store = db.stores.sessions();
        store.append(db.key, 0, entries);
        db.stores.traces().save(db.key, trace(id, "original"));
        mutate("UPDATE nonchain_session_v1 SET scope_key = ? WHERE scope_id = ?", new byte[] {1}, owner.id);
        unavailable(() -> store.load(db.key));
        unavailable(() -> store.append(db.key, 1, entries));
        unavailable(() -> db.stores.clear(db.key, 1));
        unavailable(() -> db.stores.traces().find(db.key, id));
        unavailable(() -> db.stores.traces().save(db.key, trace(id, "replacement")));
    }

    @Test
    void tracePayloadMustBelongToTheRequestedRun() throws Exception {
        var id = RunId.create();
        db.stores.traces().save(db.key, trace(id, "original"));
        var wrong = TraceCodec.encode(trace(RunId.create(), "secret")).getBytes(StandardCharsets.UTF_8);
        mutate("UPDATE nonchain_trace_v1 SET payload = ? WHERE run_id = ?", wrong, id.toString());
        var error = assertThrows(IllegalArgumentException.class, () -> db.stores.traces().find(db.key, id));
        assertFalse(error.toString().contains("secret"));
        assertNull(error.getCause());
    }

    private void mutate(String sql, byte[] payload, String id) throws SQLException {
        try (var connection = db.source.getConnection(); var update = connection.prepareStatement(sql)) {
            if (payload != null) {
                update.setBytes(1, payload);
            }
            update.setString(payload == null ? 1 : 2, id);
            assertEquals(1, update.executeUpdate());
        }
    }

    private static void unavailable(Executable work) {
        var failure = assertThrows(JdbcException.class, work);
        assertFalse(failure.toString().contains("secret"));
        assertNull(failure.getCause());
        assertEquals(0, failure.getSuppressed().length);
    }
}
