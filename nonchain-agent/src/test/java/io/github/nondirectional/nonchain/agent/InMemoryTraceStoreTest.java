package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.junit.jupiter.api.Assertions.*;

class InMemoryTraceStoreTest {
    private static final SessionKey OWNER = key("private-tenant", "private-alice", "private-agent", "private-home");

    private static SessionKey key(String tenant, String user, String agent, String session) {
        return new SessionKey(new RunIdentity(tenant, user), agent, session);
    }

    private static RunTrace trace(RunId id) {
        var root = new TraceSpan(1, 0, TraceSpan.Kind.RUN, 0, 0, TraceSpan.Outcome.OK, 0, 20, Map.of());
        var call = new TraceSpan(2, 1, TraceSpan.Kind.MODEL, 1, 0, TraceSpan.Outcome.OK, 1, 10, Map.of());
        return new RunTrace(id, RunStatus.COMPLETED, 1, OptionalLong.empty(), Optional.empty(), Optional.empty(),
                List.of(root, call));
    }

    @Test
    void lookupRequiresAllFourOwnerComponentsAndTheRunId() {
        var store = new InMemoryTraceStore(2);
        var trace = trace(RunId.create());
        store.save(OWNER, trace);
        assertEquals(trace, store.find(OWNER, trace.runId()).orElseThrow());
        assertEquals(1, trace.spans().getLast().parentId());
        assertFalse(TraceCodec.encode(trace).contains("private-"));
        assertTrue(store.find(OWNER, RunId.create()).isEmpty());
        assertTrue(store.find(OWNER, null).isEmpty());
        for (var stranger : List.of(
                key("other", "private-alice", "private-agent", "private-home"),
                key("private-tenant", "other", "private-agent", "private-home"),
                key("private-tenant", "private-alice", "other", "private-home"),
                key("private-tenant", "private-alice", "private-agent", "other"))) {
            assertTrue(store.find(stranger, trace.runId()).isEmpty());
        }
    }

    @Test
    void lruCapacityCountsCompleteTreesAndReadsChangeEvictionOrder() {
        assertThrows(IllegalArgumentException.class, () -> new InMemoryTraceStore(0));
        var store = new InMemoryTraceStore(2);
        var a = trace(RunId.create());
        var b = trace(RunId.create());
        var c = trace(RunId.create());
        store.save(OWNER, null);
        assertEquals(0, store.size());
        store.save(OWNER, a);
        store.save(OWNER, b);
        assertTrue(store.find(OWNER, a.runId()).isPresent());
        store.save(OWNER, c);
        assertEquals(2, store.size());
        assertEquals(Optional.of(a), store.find(OWNER, a.runId()));
        assertTrue(store.find(OWNER, b.runId()).isEmpty());
        assertEquals(Optional.of(c), store.find(OWNER, c.runId()));
    }

    @Test
    @Timeout(10)
    void concurrentReplaysNeverExposeAnIncompleteTree() throws Exception {
        var store = new InMemoryTraceStore(10);
        var all = new ArrayList<RunTrace>();
        for (int i = 0; i < 10; i++) {
            all.add(trace(RunId.create()));
        }
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var tasks = new ArrayList<Future<?>>();
            for (int i = 0; i < 300; i++) {
                var trace = all.get(i % all.size());
                tasks.add(pool.submit(() -> {
                    store.save(OWNER, trace);
                    assertEquals(Optional.of(trace), store.find(OWNER, trace.runId()));
                }));
            }
            for (var task : tasks) {
                task.get();
            }
        }
        assertEquals(10, store.size());
    }
}
