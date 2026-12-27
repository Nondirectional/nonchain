package io.github.nondirectional.nonchain.jdbc;

import io.github.nondirectional.nonchain.agent.SessionConflictException;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.Message;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.function.IntFunction;

import static org.junit.jupiter.api.Assertions.*;

class JdbcConcurrencyTest {
    private final JdbcFixture db = new JdbcFixture();

    @Test
    void racingFirstAndLaterBatchesHaveOneWinnerEach() throws Exception {
        var history = new ArrayList<Message>();
        for (long version : List.of(0L, 1L, 2L)) {
            var winners = race(8, i -> {
                var batch = List.of(Message.user("q" + i), Message.assistant("a" + i));
                try {
                    assertEquals(version + 1, db.reopen().sessions().append(db.key, version, batch));
                    return batch;
                } catch (SessionConflictException conflict) {
                    return List.<Message>of();
                }
            });
            assertEquals(1, winners.stream().filter(batch -> !batch.isEmpty()).count());
            winners.forEach(history::addAll);
            var snapshot = db.stores.sessions().load(db.key);
            assertEquals(version + 1, snapshot.version());
            assertEquals(history, snapshot.transcript().entries());
        }
    }

    @Test
    void clearCompetesWithAppendAtTheSameVersion() throws Exception {
        var old = Message.user("old");
        var fresh = Message.user("new");
        db.stores.sessions().append(db.key, 0, List.of(old));
        var winners = race(2, i -> {
            try {
                return i == 0 ? db.stores.clear(db.key, 1)
                        : db.reopen().sessions().append(db.key, 1, List.of(fresh));
            } catch (SessionConflictException conflict) {
                return -1L;
            }
        });
        assertEquals(List.of(-1L, 2L), winners.stream().sorted().toList());
        var found = db.stores.sessions().load(db.key);
        assertEquals(2, found.version());
        assertEquals(winners.getFirst() == 2L ? List.of() : List.of(old, fresh), found.transcript().entries());
    }

    @Test
    void simultaneousTraceWritesPublishWholeDocumentsAndDoNotAdvanceHistory() throws Exception {
        var id = RunId.create();
        var candidates = race(6, i -> {
            var trace = TraceStoreContractTest.trace(id, "version" + i);
            db.reopen().traces().save(db.key, trace);
            return trace;
        });
        assertTrue(candidates.contains(db.stores.traces().find(db.key, id).orElseThrow()));
        assertEquals(0, db.stores.sessions().load(db.key).version());
    }

    @Test
    void readersSeeExactlyOneRevisionWhileBatchesAreCleared() throws Exception {
        race(3, i -> {
            var stores = db.reopen();
            for (int n = 0; n < 16; n++) {
                if (i == 0) {
                    if (n % 2 == 0) {
                        stores.sessions().append(db.key, n, List.of(Message.user("batch " + n)));
                    } else {
                        stores.clear(db.key, n);
                    }
                } else {
                    var view = stores.sessions().load(db.key);
                    var expected = view.version() % 2 == 0 ? List.of() : List.of(Message.user("batch " + (view.version() - 1)));
                    assertEquals(expected, view.transcript().entries());
                }
            }
            return i;
        });
        assertEquals(16, db.stores.sessions().load(db.key).version());
    }

    private static <T> List<T> race(int count, IntFunction<T> operation) throws Exception {
        var start = new CyclicBarrier(count);
        var futures = new ArrayList<Future<T>>();
        try (var pool = Executors.newFixedThreadPool(count)) {
            for (int i = 0; i < count; i++) {
                int index = i;
                futures.add(pool.submit(() -> {
                    start.await(10, TimeUnit.SECONDS);
                    return operation.apply(index);
                }));
            }
            var results = new ArrayList<T>();
            for (var future : futures) {
                results.add(future.get(30, TimeUnit.SECONDS));
            }
            return results;
        }
    }
}
