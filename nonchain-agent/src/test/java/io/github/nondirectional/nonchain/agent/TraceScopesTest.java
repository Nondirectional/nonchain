package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;

import static io.github.nondirectional.nonchain.agent.TraceFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class TraceScopesTest {
    @Test
    void scopesRestoreInReverseOrderAndCannotCloseOnAnotherThread() throws Exception {
        assertTrue(TraceContext.current().isEmpty());
        var a = new TraceContext(RunId.create(), 1);
        var b = new TraceContext(a.runId(), 2);
        var outer = new TraceScope(a);
        try (outer) {
            assertEquals(Optional.of(a), TraceContext.current());
            var inner = new TraceScope(b);
            try (inner) {
                assertEquals(Optional.of(b), TraceContext.current());
                assertThrows(IllegalStateException.class, outer::close);
                try (var pool = Executors.newSingleThreadExecutor()) {
                    pool.submit(() -> {
                        assertTrue(TraceContext.current().isEmpty());
                        assertThrows(IllegalStateException.class, inner::close);
                    }).get();
                }
            }
            assertEquals(Optional.of(a), TraceContext.current());
        }
        assertTrue(TraceContext.current().isEmpty());
    }

    @Test
    void aNestedUnrecordedRunHidesAnOuterTraceAndAnExceptionRestoresIt() {
        for (boolean tracing : List.of(false, true)) {
            var contexts = new ArrayList<Optional<TraceContext>>();
            var nested = ScriptedChatModel.builder().respond(c -> {
                contexts.add(TraceContext.current());
                throw new IllegalStateException("sensitive");
            }).build();
            var outer = ScriptedChatModel.builder().respond(c -> {
                contexts.add(TraceContext.current());
                var inner = AgentRuntime.builder().telemetry(tracing
                        ? Telemetry.metadata(new InMemoryTraceStore(2)) : Telemetry.off()).build();
                var failure = inner.run(spec(nested), input().build());
                assertEquals(RunStatus.FAILED, failure.status());
                contexts.add(TraceContext.current());
                return DONE;
            }).build();
            var owner = new TraceContext(RunId.create(), 42);
            var host = new TraceScope(owner);
            try (host) {
                var result = AgentRuntime.builder().telemetry(Telemetry.metadata(new InMemoryTraceStore(1)))
                        .build().run(spec(outer), input().build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(result.runId(), contexts.getFirst().orElseThrow().runId());
                assertEquals(contexts.getFirst(), contexts.getLast());
                assertEquals(tracing, contexts.get(1).isPresent());
                assertNotEquals(contexts.getFirst(), contexts.get(1));
                assertEquals(owner, TraceContext.current().orElseThrow());
            }
            assertTrue(TraceContext.current().isEmpty());
        }
    }

    @Test
    void nestedCallbacksDoNotSeeAnUnrelatedOuterSpanOnFailureOrTermination() {
        var parent = new TraceContext(RunId.create(), 42);
        var host = new TraceScope(parent);
        try (host) {
            for (boolean tracing : List.of(false, true)) {
                var callbacks = new ArrayList<Optional<TraceContext>>();
                var model = ScriptedChatModel.builder().fail(() -> new IllegalStateException("failure")).build();
                var runtime = AgentRuntime.builder().telemetry(tracing
                        ? Telemetry.metadata(new InMemoryTraceStore(1)) : Telemetry.off())
                        .diagnostics((id, failure) -> callbacks.add(TraceContext.current())).build();
                var result = runtime.run(spec(model),
                        input().onEvent(event -> callbacks.add(TraceContext.current())).build());
                assertEquals(RunStatus.FAILED, result.status());
                assertEquals(parent, TraceContext.current().orElseThrow());
                for (var context : callbacks) {
                    assertEquals(tracing, context.isPresent());
                    context.ifPresent(c -> assertEquals(result.runId(), c.runId()));
                }
            }
        }
    }

    @Test
    void replayInsideAnotherRunNeverExposesTheSubscribersAmbientTrace() {
        var runtime = AgentRuntime.builder().telemetry(Telemetry.metadata(new InMemoryTraceStore(3))).build();
        var previous = runtime.start(spec(ScriptedChatModel.of(DONE)), input().build(), ignored -> {});
        previous.await();
        var seen = new ArrayList<Optional<TraceContext>>();
        var model = ScriptedChatModel.builder().respond(call -> {
            var active = TraceContext.current().orElseThrow();
            previous.subscribe(event -> seen.add(TraceContext.current()));
            assertEquals(active, TraceContext.current().orElseThrow());
            return DONE;
        }).build();
        var current = runtime.run(spec(model), input().build());
        assertEquals(RunStatus.COMPLETED, current.status());
        assertFalse(seen.isEmpty());
        assertTrue(seen.stream().allMatch(Optional::isEmpty));
    }

    @Test
    void workerFailureRestoresTheOriginalRootForStorageAndTerminalDelivery() {
        var seen = new ArrayList<Optional<TraceContext>>();
        var saved = new InMemoryTraceStore(1);
        var store = new TraceStore() {
            public void save(SessionKey key, RunTrace trace) {
                seen.add(TraceContext.current());
                saved.save(key, trace);
            }

            public Optional<RunTrace> find(SessionKey key, RunId id) {
                return saved.find(key, id);
            }
        };
        var spec = spec(ScriptedChatModel.builder().respond(call -> {
            throw new AssertionError("private worker failure");
        }).build());
        var request = input().build();
        var runtime = AgentRuntime.builder().telemetry(Telemetry.metadata(store)).build();
        var result = runtime.start(spec, request, event -> {
            if (event instanceof RunEvent.Started || event instanceof RunEvent.Terminal) {
                seen.add(TraceContext.current());
            }
        }).await();
        assertEquals(Optional.of(RunFailure.WORKER_ERROR), result.failure());
        var root = Optional.of(new TraceContext(result.runId(), 1));
        assertEquals(List.of(root, root, root), seen);
        var trace = store.find(SessionKey.of(spec, request), result.runId()).orElseThrow();
        assertEquals(2, trace.spans().size());
        assertEquals(RunStatus.FAILED, trace.status());
        assertTrue(trace.spans().stream().allMatch(span -> span.outcome() == TraceSpan.Outcome.ERROR));
        assertFalse(TraceCodec.encode(trace).contains("private worker failure"));
        assertTrue(TraceContext.current().isEmpty());
    }
}
