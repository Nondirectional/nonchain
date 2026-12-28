package io.github.nondirectional.nonchain.workflow;

import io.github.nondirectional.nonchain.core.RunId;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.workflow.WorkflowEvent.Type.*;
import static io.github.nondirectional.nonchain.workflow.WorkflowFailure.Code.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowFailureTest {
    @Test
    void aFailureMustNameItsNodeAndHaveAPositiveStepLimit() {
        var id = RunId.create();
        assertThrows(IllegalArgumentException.class, () -> new WorkflowFailure(id, "  ", NODE_FAILED, 1));
        assertThrows(IllegalArgumentException.class, () -> new WorkflowFailure(id, "a", NODE_FAILED, 0));
    }

    @Test
    void aResultRejectsForeignFailuresAndInconsistentHistory() {
        var id = RunId.create();
        var foreign = Optional.of(new WorkflowFailure(RunId.create(), "a", NODE_FAILED, 1));
        assertThrows(IllegalArgumentException.class,
                () -> new WorkflowResult<>(id, 1, List.of(0), List.of(), foreign));
        assertThrows(IllegalArgumentException.class,
                () -> new WorkflowResult<>(id, 1, List.of(0), List.of("a"), Optional.empty()));
        assertThrows(IllegalArgumentException.class,
                () -> new WorkflowResult<>(id, 1, List.of(0, 1), List.of(), Optional.empty()));

        var snapshot = Optional.of(new WorkflowFailure(id, "a", SNAPSHOT_FAILED, 1));
        assertEquals(List.of(0), new WorkflowResult<>(id, 1, List.of(0), List.of("a"), snapshot).history());
        assertThrows(IllegalArgumentException.class,
                () -> new WorkflowResult<>(id, 1, List.of(0, 1), List.of("a"), snapshot));
    }

    @Test
    void shouldEmitErrorEventsOnNodeFailure() {
        var events = new ArrayList<WorkflowEvent<Integer>>();
        var routed = new AtomicInteger();
        var result = Workflow.<Integer>builder().startAt("first")
                .step("first", n -> { throw new IllegalArgumentException("private cause"); })
                .route("first", n -> {
                    routed.incrementAndGet();
                    return Workflow.END;
                }).onEvent(events::add).build().run(0);
        assertEquals(0, routed.get());
        assertEquals(List.of(0), result.history());
        assertTrue(result.executedNodes().isEmpty());
        assertEquals(List.of(WORKFLOW_START, NODE_START, NODE_ERROR, WORKFLOW_ERROR, WORKFLOW_END),
                events.stream().map(WorkflowEvent::type).toList());
        checkFailure(result, events, "first", NODE_FAILED);
        assertTrue(events.stream().allMatch(e -> e.state().equals(Optional.of(0))));
    }

    @Test
    void shouldEmitErrorEventsOnEdgeRouteFailure() {
        var events = new ArrayList<WorkflowEvent<Integer>>();
        var result = Workflow.<Integer>builder().startAt("first").step("first", n -> n + 1)
                .route("first", n -> { throw new IllegalStateException("private cause"); })
                .onEvent(events::add).build().run(0);
        assertEquals(List.of(0, 1), result.history());
        assertEquals(List.of("first"), result.executedNodes());
        assertEquals(List.of(WORKFLOW_START, NODE_START, NODE_END, NODE_ERROR, WORKFLOW_ERROR, WORKFLOW_END),
                events.stream().map(WorkflowEvent::type).toList());
        checkFailure(result, events, "first", ROUTE_FAILED);
        assertEquals(List.of(0, 0, 1, 1, 1, 1), events.stream().map(e -> e.state().orElseThrow()).toList());
    }

    static <S> void checkFailure(WorkflowResult<S> result, List<WorkflowEvent<S>> events, String node,
                                 WorkflowFailure.Code code) {
        var error = result.failure().orElseThrow();
        assertEquals(result.runId(), error.runId());
        assertEquals(node, error.node());
        assertEquals(code, error.code());
        assertEquals(List.of(NODE_ERROR, WORKFLOW_ERROR, WORKFLOW_END),
                events.subList(events.size() - 3, events.size()).stream().map(WorkflowEvent::type).toList());
        assertEquals(1, events.stream().filter(e -> e.type() == WORKFLOW_END).count());
        assertEquals(Optional.of(node), events.get(events.size() - 3).node());
        assertEquals(Optional.empty(), events.get(events.size() - 2).node());
        assertEquals(Optional.empty(), events.getLast().node());
        assertEquals(result.executedNodes(), events.getLast().executedNodes());
        for (int i = 0; i < events.size(); i++) {
            var event = events.get(i);
            assertEquals(result.runId(), event.runId());
            assertEquals(i >= events.size() - 3 ? result.failure() : Optional.empty(), event.failure());
        }
        assertFalse((events.toString() + result + error).contains("private"));
    }

    @Test
    void failuresReturnTheLocationAfterDeliveringTheErrorSequence() {
        var events = new ArrayList<WorkflowEvent<WorkflowExecutionTest.Review>>();
        var original = new WorkflowExecutionTest.Review(-1, "待检查");
        var result = WorkflowExecutionTest.review().onEvent(events::add).build().run(original);
        checkFailure(result, events, "check", NODE_FAILED);
        assertEquals(List.of(original), result.history());
        assertEquals(List.of("check"), events.stream().filter(e -> e.type() == NODE_START)
                .map(e -> e.node().orElseThrow()).toList());
    }

    @Test
    void noListenerIsNeededForAFailureResult() {
        var result = WorkflowExecutionTest.review().build().run(new WorkflowExecutionTest.Review(-1, "private input"));
        assertEquals("check", result.failure().orElseThrow().node());
        assertEquals(result.runId(), result.failure().orElseThrow().runId());
        assertEquals(NODE_FAILED, result.failure().orElseThrow().code());
        assertFalse(result.toString().contains("private"));
    }

    @Test
    void shouldEmitErrorWhenNodeNotFound() {
        var events = new ArrayList<WorkflowEvent<Integer>>();
        var result = Workflow.<Integer>builder().startAt("first").step("first", n -> n + 1)
                .route("first", n -> "missing").onEvent(events::add).build().run(0);
        checkFailure(result, events, "missing", UNKNOWN_NODE);
        assertEquals(List.of("first"), result.executedNodes());
        assertEquals(List.of(0, 1), result.history());
        assertEquals(1, events.stream().filter(e -> e.type() == NODE_START).count());
    }

    @Test
    void onlyTheTrustedDiagnosticReceivesTheOriginalCause() {
        var cause = new IllegalStateException("private cause", new Exception("nested secret"));
        var diagnostics = new ArrayList<WorkflowFailure>();
        var traces = new ArrayList<WorkflowTrace<Integer>>();
        var observed = new AtomicReference<Throwable>();
        var result = Workflow.<Integer>builder().startAt("boom")
                .step("boom", ignored -> { throw cause; }).end("boom").traceTo(traces::add)
                .diagnostics((error, t) -> {
                    diagnostics.add(error);
                    observed.set(t);
                    throw new AssertionError("unavailable");
                }).build().run(1);
        assertSame(cause, observed.get());
        assertEquals(List.of(result.failure().orElseThrow()), diagnostics);
        assertEquals(result.runId(), diagnostics.getFirst().runId());
        var trace = traces.getFirst();
        assertEquals(result.runId(), trace.runId());
        assertEquals(Optional.of(NODE_FAILED), trace.failure());
        assertEquals(trace.failure(), trace.nodes().getFirst().failure());
        assertEquals("boom", trace.nodes().getFirst().name());
        assertFalse((diagnostics.toString() + result + trace + trace.nodes()).contains("private"));
    }

    @Test
    void invalidReturnsDoNotTurnIntoSilentSuccesses() {
        var invalid = Workflow.<Integer>builder().startAt("step").step("step", n -> null).end("step").build().run(0);
        assertEquals(NODE_FAILED, invalid.failure().orElseThrow().code());
        assertEquals(0, invalid.state());
        assertEquals(List.of(0), invalid.history());
        assertTrue(invalid.executedNodes().isEmpty());
        for (String name : new String[]{null, "", " "}) {
            var brokenRoute = Workflow.<Integer>builder().startAt("step")
                    .step("step", n -> n + 1).route("step", n -> name).build().run(0);
            assertEquals(ROUTE_FAILED, brokenRoute.failure().orElseThrow().code());
            assertEquals("step", brokenRoute.failure().orElseThrow().node());
            assertEquals(List.of(0, 1), brokenRoute.history());
        }
    }
}
