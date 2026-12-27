package io.github.nondirectional.nonchain.workflow;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.workflow.WorkflowEvent.Type.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowEventsTest {
    @Test
    void workflowSubscriptionsReceiveTheWholeRun() {
        var events = new ArrayList<WorkflowEvent<Integer>>();
        var result = Workflow.<Integer>builder().startAt("step")
                .step("step", n -> n + 1).end("step").onEvent(events::add).build().run(0);
        assertEquals(List.of(WORKFLOW_START, NODE_START, NODE_END, WORKFLOW_END),
                events.stream().map(WorkflowEvent::type).toList());
        assertEquals(List.of(0, 0, 1, 1), events.stream().map(e -> e.state().orElseThrow()).toList());
        assertEquals(List.of("step"), events.getLast().executedNodes());
        assertTrue(events.stream().allMatch(e -> result.runId().equals(e.runId())));
    }

    @Test
    void multipleListenersReceiveIndependentSnapshotsInOrder() {
        var order = new ArrayList<String>();
        var first = new ArrayList<WorkflowEvent<List<String>>>();
        var second = new ArrayList<WorkflowEvent<List<String>>>();
        var initial = new ArrayList<>(List.of("private input"));
        var result = Workflow.<List<String>>builder().startAt("step")
                .step("step", words -> {
                    words.add("finished");
                    return words;
                }).end("step").snapshot(ArrayList::new)
                .onEvent(event -> {
                    first.add(event);
                    order.add("first");
                    event.state().orElseThrow().clear();
                    throw new AssertionError("observer failure");
                }).onEvent(event -> {
                    second.add(event);
                    order.add("second");
                }).build().run(initial);
        assertEquals(List.of("first", "second", "first", "second", "first", "second", "first", "second"), order);
        assertTrue(result.failure().isEmpty());
        assertEquals(List.of("private input", "finished"), result.state());
        assertEquals(List.of(List.of("private input"), List.of("private input", "finished")), result.history());
        assertEquals(first.stream().map(WorkflowEvent::type).toList(), second.stream().map(WorkflowEvent::type).toList());
        assertTrue(first.stream().allMatch(e -> e.state().orElseThrow().isEmpty()));
        assertEquals(List.of("private input"), second.getFirst().state().orElseThrow());
        assertEquals(result.state(), second.getLast().state().orElseThrow());
        assertFalse(second.toString().contains("private"));
        second.getLast().state().orElseThrow().clear();
        assertEquals(2, second.get(2).state().orElseThrow().size());
        assertEquals(2, result.history().getLast().size());
        assertEquals(2, result.state().size());
    }

    @Test
    void aFailedListenerSnapshotNeverGivesAccessToTheActiveObject() {
        var samples = new AtomicInteger();
        var events = new ArrayList<WorkflowEvent<List<Integer>>>();
        var result = Workflow.<List<Integer>>builder().startAt("step").step("step", list -> list).end("step")
                .snapshot(list -> samples.incrementAndGet() == 2 ? null : new ArrayList<>(list))
                .onEvent(events::add).build().run(new ArrayList<>(List.of(42)));
        assertEquals(4, events.size());
        assertEquals(Optional.empty(), events.getFirst().state());
        assertEquals(List.of(42), events.getLast().state().orElseThrow());
        assertTrue(result.failure().isEmpty());
    }

    @Test
    void failuresInEveryObserverLeaveTheBusinessFailureIntact() {
        var events = new ArrayList<WorkflowEvent<Integer>>();
        var result = Workflow.<Integer>builder().startAt("fail")
                .step("fail", n -> { throw new IllegalArgumentException(); }).end("fail")
                .onEvent(e -> { throw new RuntimeException(); })
                .onEvent(e -> { throw new AssertionError(); }).onEvent(events::add)
                .diagnostics((error, cause) -> { throw new AssertionError(); }).build().run(1);
        WorkflowFailureTest.checkFailure(result, events, "fail", WorkflowFailure.Code.NODE_FAILED);
    }
}
