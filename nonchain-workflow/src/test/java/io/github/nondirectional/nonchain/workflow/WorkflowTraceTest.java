package io.github.nondirectional.nonchain.workflow;

import io.github.nondirectional.nonchain.core.RunId;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.workflow.WorkflowFailure.Code.*;
import static io.github.nondirectional.nonchain.workflow.WorkflowTrace.Recording.ALLOW_STATE;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowTraceTest {
    @Test
    void contextRequiresPositiveStepsAndTraceRequiresLocalSpansInOrder() {
        var root = RunId.create();
        assertThrows(IllegalArgumentException.class, () -> new WorkflowTrace.Context(root, 0));
        var first = new WorkflowTrace.Node<Integer>(new WorkflowTrace.Context(root, 1), "a", Optional.empty(),
                Optional.empty(), Optional.empty());
        var second = new WorkflowTrace.Node<Integer>(new WorkflowTrace.Context(root, 2), "b", Optional.empty(),
                Optional.empty(), Optional.empty());
        var foreign = new WorkflowTrace.Node<Integer>(new WorkflowTrace.Context(RunId.create(), 1), "a",
                Optional.empty(), Optional.empty(), Optional.empty());
        assertThrows(IllegalArgumentException.class,
                () -> new WorkflowTrace<>(root, Optional.empty(), "flow", "a", List.of(foreign), Optional.empty()));
        assertThrows(IllegalArgumentException.class,
                () -> new WorkflowTrace<>(root, Optional.empty(), "flow", "a", List.of(second, first), Optional.empty()));
        assertThrows(IllegalArgumentException.class,
                () -> new WorkflowTrace<>(root, Optional.empty(), "flow", "a", List.of(first, first), Optional.empty()));
    }

    @Test
    void graphRunProducesRootAndNodeSpans() {
        var traces = new ArrayList<WorkflowTrace<Integer>>();
        var flow = Workflow.<Integer>builder().name("review").startAt("a")
                .step("a", n -> n + 1).route("a", n -> "b")
                .step("b", n -> n + 1).end("b")
                .traceTo(traces::add).redactState(n -> n).build();
        var result = flow.run(0, ALLOW_STATE);
        assertEquals(1, traces.size());
        var trace = traces.getFirst();
        assertEquals("review", trace.name());
        assertEquals("a", trace.startAt());
        assertEquals(result.runId(), trace.runId());
        assertTrue(trace.parent().isEmpty());
        assertTrue(trace.failure().isEmpty());
        assertEquals(List.of("a", "b"), trace.nodes().stream().map(WorkflowTrace.Node::name).toList());
        for (int i = 0; i < trace.nodes().size(); i++) {
            var span = trace.nodes().get(i);
            assertEquals(new WorkflowTrace.Context(trace.runId(), i + 1), span.context());
            assertEquals(i, span.input().orElseThrow());
            assertEquals(i + 1, span.output().orElseThrow());
            assertTrue(span.failure().isEmpty());
        }
        assertThrows(UnsupportedOperationException.class, trace.nodes()::clear);
        assertTrue(WorkflowTrace.current().isEmpty());
    }

    @Test
    void errorFromNodeClosesSpanStackAndAllowsSameThreadRerun() {
        var traces = new ArrayList<WorkflowTrace<Integer>>();
        var cause = new AssertionError("private detail");
        var diagnostics = new ArrayList<WorkflowFailure>();
        var errors = new ArrayList<Throwable>();
        var failing = Workflow.<Integer>builder().startAt("fail")
                .diagnostics((failure, error) -> {
                    diagnostics.add(failure);
                    errors.add(error);
                })
                .step("fail", n -> { throw cause; }).end("fail").traceTo(traces::add).build();
        assertSame(cause, assertThrows(AssertionError.class, () -> failing.run(1)));
        assertTrue(WorkflowTrace.current().isEmpty());
        var failed = traces.getFirst();
        assertEquals(1, diagnostics.size());
        assertEquals(1, errors.size());
        assertSame(cause, errors.getFirst());
        assertEquals(failed.runId(), diagnostics.getFirst().runId());
        assertEquals("fail", diagnostics.getFirst().node());
        assertEquals(NODE_FAILED, diagnostics.getFirst().code());
        assertEquals(Optional.of(NODE_FAILED), failed.failure());
        assertTrue(failed.parent().isEmpty());
        assertEquals(failed.failure(), failed.nodes().getFirst().failure());
        assertEquals(failed.runId(), failed.nodes().getFirst().context().runId());
        assertFalse(failed.toString().contains("private"));
        var result = Workflow.<Integer>builder().startAt("ok")
                .step("ok", n -> n).end("ok").traceTo(traces::add).build().run(2);
        assertEquals(2, traces.size());
        var next = traces.getLast();
        assertNotEquals(failed.runId(), result.runId());
        assertEquals(result.runId(), next.runId());
        assertTrue(next.parent().isEmpty());
        assertTrue(next.failure().isEmpty());
        assertTrue(next.nodes().getFirst().failure().isEmpty());
        assertTrue(WorkflowTrace.current().isEmpty());
    }

    @Test
    void noTraceWhenStoreNotConfigured() {
        var redactions = new AtomicInteger();
        var seen = new ArrayList<Optional<WorkflowTrace.Context>>();
        var result = Workflow.<String>builder().startAt("read").step("read", text -> {
            seen.add(WorkflowTrace.current());
            return text;
        }).end("read").redactState(text -> {
            redactions.incrementAndGet();
            return text;
        }).build().run("private", ALLOW_STATE);
        assertNotNull(result.runId());
        assertEquals(List.of(Optional.empty()), seen);
        assertEquals(0, redactions.get());
    }

    @Test
    void metadataIsTheDefaultAndStateRequiresBothAPolicyAndPerRunConsent() {
        var traces = new ArrayList<WorkflowTrace<String>>();
        var calls = new AtomicInteger();
        var builder = Workflow.<String>builder().startAt("read")
                .step("read", s -> s + " output").end("read").traceTo(traces::add);
        builder.build().run("private", ALLOW_STATE);
        var flow = builder.redactState(s -> {
            calls.incrementAndGet();
            return s.replace("private", "safe");
        }).build();
        flow.run("private");
        assertEquals(0, calls.get());
        flow.run("private", ALLOW_STATE);
        flow.run("private");
        assertEquals(2, calls.get());
        assertEquals(4, traces.size());
        for (int i = 0; i < traces.size(); i++) {
            var span = traces.get(i).nodes().getFirst();
            assertEquals(i == 2 ? Optional.of("safe") : Optional.empty(), span.input());
            assertEquals(i == 2 ? Optional.of("safe output") : Optional.empty(), span.output());
            assertFalse(span.toString().contains("safe"));
        }
    }

    @Test
    void redactionFailureDiscardsEveryStateAndSinkFailureDoesNotChangeTheResult() {
        for (boolean throwsError : List.of(true, false)) {
            var calls = new AtomicInteger();
            var traces = new ArrayList<WorkflowTrace<Integer>>();
            var result = Workflow.<Integer>builder().startAt("review")
                    .step("review", n -> n + 1).route("review", n -> n == 3 ? Workflow.END : "review")
                    .traceTo(trace -> {
                        traces.add(trace);
                        throw new AssertionError("store failed");
                    }).redactState(n -> {
                        if (calls.incrementAndGet() == 4) {
                            if (throwsError) {
                                throw new IllegalStateException("private detail");
                            }
                            return null;
                        }
                        return n;
                    }).build().run(0, ALLOW_STATE);
            assertTrue(result.failure().isEmpty());
            assertEquals(3, result.state());
            assertEquals(4, calls.get());
            assertEquals(3, traces.getFirst().nodes().size());
            assertTrue(traces.getFirst().nodes().stream().allMatch(n -> n.input().isEmpty() && n.output().isEmpty()));
        }
    }

    @Test
    void routeFailureMarksTheCompletedNodeAndPendingFailuresDoNotCreatePhantomSpans() {
        var traces = new ArrayList<WorkflowTrace<String>>();
        var cause = new IllegalArgumentException("private cause");
        var diagnostics = new ArrayList<WorkflowFailure>();
        var errors = new ArrayList<Throwable>();
        var route = Workflow.<String>builder().startAt("a").step("a", s -> s + "!")
                .diagnostics((failure, error) -> {
                    diagnostics.add(failure);
                    errors.add(error);
                })
                .route("a", s -> { throw cause; }).traceTo(traces::add).redactState(s -> s.length() + " chars")
                .build().run("private", ALLOW_STATE);
        var failed = traces.getFirst();
        assertEquals(1, diagnostics.size());
        assertEquals(1, errors.size());
        assertSame(cause, errors.getFirst());
        assertEquals(failed.runId(), diagnostics.getFirst().runId());
        assertEquals("a", diagnostics.getFirst().node());
        assertEquals(ROUTE_FAILED, diagnostics.getFirst().code());
        assertEquals(Optional.of(ROUTE_FAILED), failed.failure());
        assertEquals(route.runId(), failed.runId());
        assertEquals(failed.failure(), failed.nodes().getFirst().failure());
        assertEquals("8 chars", failed.nodes().getFirst().output().orElseThrow());
        for (var code : List.of(UNKNOWN_NODE, STEP_LIMIT)) {
            var pending = Workflow.<String>builder().startAt("a").maxSteps(code == STEP_LIMIT ? 1 : 2)
                    .step("a", n -> n).route("a", s -> "private dynamic destination")
                    .traceTo(traces::add).build().run("private");
            assertEquals(code, pending.failure().orElseThrow().code());
            assertEquals("private dynamic destination", pending.failure().orElseThrow().node());
            var trace = traces.getLast();
            assertEquals(Optional.of(code), trace.failure());
            assertEquals(1, trace.nodes().size());
            assertTrue(trace.nodes().getFirst().failure().isEmpty());
            assertEquals("a", trace.nodes().getFirst().name());
        }
        assertFalse(traces.toString().contains("private"));
    }

    @Test
    void nestedRunsMaskOuterContextAndRestoreItEvenOnFailures() {
        var observed = new ArrayList<Optional<WorkflowTrace.Context>>();
        var outer = new ArrayList<WorkflowTrace<Integer>>();
        var inner = new ArrayList<WorkflowTrace<Integer>>();
        var nested = Workflow.<Integer>builder().startAt("inner")
                .step("inner", n -> {
                    observed.add(WorkflowTrace.current());
                    throw new IllegalArgumentException();
                }).end("inner").diagnostics((f, t) -> observed.add(WorkflowTrace.current()))
                .traceTo(t -> {
                    inner.add(t);
                    observed.add(WorkflowTrace.current());
                }).build();
        var disabled = Workflow.<Integer>builder().startAt("disabled")
                .step("disabled", n -> {
                    observed.add(WorkflowTrace.current());
                    return n;
                }).end("disabled").build();
        var result = Workflow.<Integer>builder().startAt("outer").step("outer", n -> {
            observed.add(WorkflowTrace.current());
            nested.run(n);
            observed.add(WorkflowTrace.current());
            disabled.run(n);
            observed.add(WorkflowTrace.current());
            return n;
        }).route("outer", n -> {
            observed.add(WorkflowTrace.current());
            return Workflow.END;
        }).traceTo(outer::add).build().run(0);
        var parent = Optional.of(new WorkflowTrace.Context(result.runId(), 1));
        var child = Optional.of(new WorkflowTrace.Context(inner.getFirst().runId(), 1));
        assertEquals(parent, inner.getFirst().parent());
        assertEquals(List.of(parent, child, Optional.empty(), Optional.empty(), parent,
                Optional.empty(), parent, parent), observed);
        assertTrue(outer.getFirst().parent().isEmpty());
        assertTrue(WorkflowTrace.current().isEmpty());
    }

    @Test
    void concurrentRecordingDoesNotMixContextsOrStatePermissions() throws Exception {
        var records = new ConcurrentHashMap<WorkflowTrace.Context, WorkflowTrace<Integer>>();
        var seen = new ConcurrentHashMap<Integer, WorkflowTrace.Context>();
        var overlap = new CyclicBarrier(2);
        var flow = Workflow.<Integer>builder().startAt("check").step("check", n -> {
            var current = WorkflowTrace.current().orElseThrow();
            if (n < 2) {
                // Hold one metadata-only run and one opted-in run inside the same shared function.
                try {
                    overlap.await(5, TimeUnit.SECONDS);
                } catch (Exception stalled) {
                    throw new AssertionError(stalled);
                }
                assertEquals(current, WorkflowTrace.current().orElseThrow());
            }
            seen.put(n, current);
            return n + 1;
        }).end("check").traceTo(t -> records.put(t.nodes().getFirst().context(), t)).redactState(i -> i).build();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var futures = new ArrayList<java.util.concurrent.Future<WorkflowResult<Integer>>>();
            for (int i = 0; i < 32; i++) {
                int n = i;
                futures.add(pool.submit(() -> n % 2 == 0 ? flow.run(n) : flow.run(n, ALLOW_STATE)));
            }
            var ids = new HashSet<>();
            for (int n = 0; n < futures.size(); n++) {
                var result = futures.get(n).get(5, TimeUnit.SECONDS);
                assertTrue(ids.add(result.runId()));
                assertEquals(List.of(n, n + 1), result.history());
                assertTrue(result.failure().isEmpty());
                assertEquals(new WorkflowTrace.Context(result.runId(), 1), seen.get(n));
                var trace = records.get(seen.get(n));
                assertTrue(trace.parent().isEmpty());
                assertEquals(n % 2 == 0 ? Optional.empty() : Optional.of(n),
                        trace.nodes().getFirst().input());
            }
        }
        assertEquals(32, records.size());
    }

    @Test
    void aMutatingPolicyCanOnlyTouchAnIsolatedCopy() {
        var traces = new ArrayList<WorkflowTrace<List<String>>>();
        var external = new ArrayList<List<String>>();
        var result = Workflow.<List<String>>builder().startAt("a").snapshot(ArrayList::new)
                .step("a", words -> {
                    words.add("final");
                    return words;
                }).end("a").traceTo(traces::add).redactState(words -> {
                    words.removeFirst();
                    external.add(words);
                    return words;
                }).build().run(new ArrayList<>(List.of("private", "public")), ALLOW_STATE);
        external.forEach(List::clear);
        assertEquals(List.of("private", "public", "final"), result.state());
        assertEquals(List.of("private", "public"), result.history().getFirst());
        var span = traces.getFirst().nodes().getFirst();
        assertEquals(List.of("public"), span.input().orElseThrow());
        assertEquals(List.of("public", "final"), span.output().orElseThrow());
    }

    @Test
    void failureToSnapshotACompletedNodeRemovesEarlierPayloads() {
        var traces = new ArrayList<WorkflowTrace<Integer>>();
        var result = Workflow.<Integer>builder().startAt("a").snapshot(n -> n == 2 ? null : n)
                .step("a", n -> n + 1).route("a", n -> "a").traceTo(traces::add)
                .redactState(n -> n).build().run(0, ALLOW_STATE);
        assertEquals(SNAPSHOT_FAILED, result.failure().orElseThrow().code());
        assertEquals(List.of("a", "a"), result.executedNodes());
        assertEquals(List.of(0, 1), result.history());
        var trace = traces.getFirst();
        assertEquals(Optional.of(SNAPSHOT_FAILED), trace.failure());
        assertEquals(2, trace.nodes().size());
        assertEquals(trace.failure(), trace.nodes().getLast().failure());
        assertTrue(trace.nodes().stream().allMatch(n -> n.input().isEmpty() && n.output().isEmpty()));
    }
}
