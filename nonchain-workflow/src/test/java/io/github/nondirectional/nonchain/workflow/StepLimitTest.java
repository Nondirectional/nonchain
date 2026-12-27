package io.github.nondirectional.nonchain.workflow;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.workflow.WorkflowEvent.Type.*;
import static io.github.nondirectional.nonchain.workflow.WorkflowFailure.Code.STEP_LIMIT;
import static io.github.nondirectional.nonchain.workflow.WorkflowFailureTest.checkFailure;
import static org.junit.jupiter.api.Assertions.*;

class StepLimitTest {
    @Test
    void shouldRejectNonPositiveMaxSteps() {
        for (int limit : List.of(0, -3)) {
            var error = assertThrows(IllegalArgumentException.class, () -> Workflow.builder().maxSteps(limit));
            assertTrue(error.getMessage().contains("maxSteps"));
            assertTrue(error.getMessage().contains(Integer.toString(limit)));
        }
    }

    @Test
    void shouldStopSelfLoopAtMaxStepsAndEmitErrorSequence() {
        var events = new ArrayList<WorkflowEvent<Integer>>();
        var runs = new ArrayList<Integer>();
        var result = Workflow.<Integer>builder().startAt("loop").maxSteps(2).step("loop", n -> {
            runs.add(n + 1);
            return n + 1;
        }).route("loop", n -> "loop").onEvent(events::add).build().run(0);
        assertEquals(List.of(1, 2), runs);
        assertEquals(List.of(WORKFLOW_START, NODE_START, NODE_END, NODE_START, NODE_END, NODE_ERROR,
                WORKFLOW_ERROR, WORKFLOW_END), events.stream().map(WorkflowEvent::type).toList());
        checkFailure(result, events, "loop", STEP_LIMIT);
        assertEquals(2, result.failure().orElseThrow().maxSteps());
        assertEquals(List.of("loop", "loop"), result.executedNodes());
        assertEquals(List.of(0, 1, 2), result.history());
        assertEquals(2, events.getLast().state().orElseThrow());
    }

    @Test
    void shouldCompleteLoopAtExactMaxStepsAndResetPerRun() {
        var events = new ArrayList<WorkflowEvent<Integer>>();
        var loop = Workflow.<Integer>builder().startAt("loop").maxSteps(3).step("loop", n -> n + 1)
                .route("loop", n -> n < 3 ? "loop" : Workflow.END).onEvent(events::add).build();
        var first = loop.run(0);
        var second = loop.run(0);
        assertNotEquals(first.runId(), second.runId());
        for (var result : List.of(first, second)) {
            assertTrue(result.failure().isEmpty());
            assertEquals(3, result.state());
            assertEquals(List.of("loop", "loop", "loop"), result.executedNodes());
            var own = events.stream().filter(e -> e.runId().equals(result.runId())).toList();
            assertEquals(8, own.size());
            assertEquals(WORKFLOW_END, own.getLast().type());
            assertTrue(own.stream().allMatch(e -> e.failure().isEmpty()));
        }
    }

    @Test
    void shouldReportPendingNodeWhenLimitReached() {
        var calls = new AtomicInteger();
        var events = new ArrayList<WorkflowEvent<Integer>>();
        var result = Workflow.<Integer>builder().startAt("a").maxSteps(1)
                .step("a", n -> n + 1).route("a", n -> "b")
                .step("b", n -> calls.incrementAndGet()).end("b")
                .onEvent(events::add).build().run(0);
        checkFailure(result, events, "b", STEP_LIMIT);
        assertEquals(0, calls.get());
        assertEquals(List.of("a"), result.executedNodes());
        assertEquals(1, result.failure().orElseThrow().maxSteps());
        assertEquals(List.of(0, 1), result.history());
        assertEquals(1, events.stream().filter(e -> e.type() == NODE_START).count());
        var review = WorkflowExecutionTest.review().maxSteps(1).build()
                .run(new WorkflowExecutionTest.Review(2, "待检查"));
        assertEquals("hold", review.failure().orElseThrow().node());
        assertEquals(List.of("check"), review.executedNodes());
    }

    @Test
    void defaultLimitIsOneThousandAndRunsDoNotRecurse() {
        var result = Workflow.<Integer>builder().startAt("a")
                .step("a", n -> n + 1).route("a", n -> "a").build().run(0);
        assertEquals(STEP_LIMIT, result.failure().orElseThrow().code());
        assertEquals(1000, result.failure().orElseThrow().maxSteps());
        assertEquals(1000, result.state());
        assertEquals(1001, result.history().size());
    }
}
