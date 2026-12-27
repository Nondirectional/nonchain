package io.github.nondirectional.nonchain.examples.workflow;

import io.github.nondirectional.nonchain.workflow.WorkflowFailure;
import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class WorkflowExampleTest {
    @Test
    void routesOnTheCheckedStateAndPreservesItsSnapshot() {
        var hold = IssueReview.run(2, 2);
        var ready = IssueReview.run(0, 2);
        assertTrue(hold.failure().isEmpty());
        assertTrue(ready.failure().isEmpty());
        assertNotEquals(hold.runId(), ready.runId());
        assertEquals(List.of("check", "hold"), hold.executedNodes());
        assertEquals(List.of("check", "ready"), ready.executedNodes());
        assertEquals(new IssueReview.Review(2, "待修复"), hold.state());
        assertEquals(new IssueReview.Review(0, "可发布"), ready.state());
        assertEquals(new IssueReview.Review(2, "待检查"), hold.history().get(1));
        assertEquals(new IssueReview.Review(0, "待检查"), ready.history().get(1));
    }

    @Test
    void failuresLocateTheFailedOrUnstartedNodeInTheSameRun() {
        var invalid = IssueReview.run(-1, 2);
        assertEquals(new WorkflowFailure(invalid.runId(), "check", WorkflowFailure.Code.NODE_FAILED, 2),
                invalid.failure().orElseThrow());
        assertTrue(invalid.executedNodes().isEmpty());
        var limited = IssueReview.run(2, 1);
        assertEquals(new WorkflowFailure(limited.runId(), "hold", WorkflowFailure.Code.STEP_LIMIT, 1),
                limited.failure().orElseThrow());
        assertEquals(List.of("check"), limited.executedNodes());
        assertEquals("待检查", limited.state().status());
    }
}
