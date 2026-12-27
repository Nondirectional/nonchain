package io.github.nondirectional.nonchain.workflow;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static io.github.nondirectional.nonchain.workflow.WorkflowEvent.Type.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkflowExecutionTest {
    record Review(int openIssues, String status) {}

    static Workflow.Builder<Review> review() {
        return Workflow.<Review>builder().startAt("check").maxSteps(2)
                .step("check", state -> {
                    if (state.openIssues() < 0) {
                        throw new IllegalArgumentException("问题数为负");
                    }
                    return state;
                })
                .route("check", state -> state.openIssues() == 0 ? "ready" : "hold")
                .step("ready", state -> new Review(0, "可发布")).end("ready")
                .step("hold", state -> new Review(state.openIssues(), "待修复")).end("hold");
    }

    @Test
    void shouldEmitAllEventTypes() {
        var events = new ArrayList<WorkflowEvent<Review>>();
        var result = review().onEvent(events::add).build().run(new Review(2, "待检查"));
        assertEquals(List.of(WORKFLOW_START, NODE_START, NODE_END, NODE_START, NODE_END, WORKFLOW_END),
                events.stream().map(WorkflowEvent::type).toList());
        assertEquals(List.of("", "check", "check", "hold", "hold", ""),
                events.stream().map(e -> e.node().orElse("")).toList());
        assertEquals(List.of("check", "hold"), result.executedNodes());
        assertEquals(result.executedNodes(), events.getLast().executedNodes());
        assertTrue(events.stream().allMatch(e -> e.runId().equals(result.runId()) && e.failure().isEmpty()));
        assertThrows(UnsupportedOperationException.class, () -> events.getLast().executedNodes().clear());
    }

    @Test
    void shouldWorkWithoutEventCallback() {
        var result = Workflow.<Integer>builder().startAt("answer")
                .step("answer", n -> n + 1).end("answer").build().run(41);
        assertEquals(42, result.state());
        assertEquals(List.of("answer"), result.executedNodes());
        assertEquals(List.of(41, 42), result.history());
        assertNotNull(result.runId());
        assertEquals(Optional.empty(), result.failure());
        assertThrows(UnsupportedOperationException.class, result.history()::clear);
        assertThrows(UnsupportedOperationException.class, result.executedNodes()::clear);
    }

    @Test
    void shouldProvideCorrectStateAtEachEvent() {
        var events = new ArrayList<WorkflowEvent<Integer>>();
        var result = Workflow.<Integer>builder().startAt("one")
                .step("one", n -> n + 1).route("one", n -> "two")
                .step("two", n -> n + 1).end("two").onEvent(events::add).build().run(0);
        assertEquals(List.of(0, 0, 1, 1, 2, 2), events.stream().map(e -> e.state().orElseThrow()).toList());
        assertEquals(List.of(0, 1, 2), result.history());
    }

    @Test
    void shouldHandleConditionalRouting() {
        var flow = review().build();
        for (int count : List.of(0, 2)) {
            var input = new Review(count, "待检查");
            var result = flow.run(input);
            assertTrue(result.failure().isEmpty());
            assertEquals(List.of("check", count == 0 ? "ready" : "hold"), result.executedNodes());
            assertEquals(new Review(count, count == 0 ? "可发布" : "待修复"), result.state());
            assertEquals(List.of(input, input, result.state()), result.history());
        }
        var routed = Workflow.<Integer>builder().startAt("start")
                .step("start", i -> 1).route("start", i -> i == 1 ? "right" : "left")
                .step("right", i -> i + 1).end("right")
                .step("left", i -> -1).end("left").build().run(0);
        assertEquals(List.of("start", "right"), routed.executedNodes());
        assertEquals(2, routed.state());
    }

    @Test
    void definitionsAreValidatedAndCopiedWhenBuilt() {
        assertThrows(IllegalStateException.class, () -> Workflow.builder().build());
        assertThrows(IllegalArgumentException.class, () -> Workflow.builder().startAt(" "));
        assertThrows(IllegalArgumentException.class, () -> Workflow.builder().step(Workflow.END, s -> s));
        assertThrows(IllegalStateException.class, () -> Workflow.builder().startAt("a").step("a", s -> s).build());
        assertThrows(IllegalStateException.class, () -> review().startAt("missing").build());
        assertThrows(IllegalStateException.class, () -> review().end("missing").build());
        assertThrows(IllegalStateException.class, () -> review().end("check"));
        assertThrows(IllegalStateException.class, () -> review().route("hold", s -> "check"));
        assertThrows(IllegalStateException.class, () -> review().step("check", s -> s));
        assertThrows(NullPointerException.class, () -> review().build().run(null));
        var builder = review();
        var events = new ArrayList<WorkflowEvent<Review>>();
        var flow = builder.build();
        builder.maxSteps(1).startAt("hold").onEvent(events::add);
        assertEquals(List.of("check", "ready"), flow.run(new Review(0, "待检查")).executedNodes());
        assertTrue(events.isEmpty());
    }

    @Test
    void sharedDefinitionsKeepConcurrentRunsIndependent() throws Exception {
        var flow = review().build();
        var ids = new HashSet<>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<Future<WorkflowResult<Review>>>();
            for (int i = 0; i < 40; i++) {
                var input = new Review(i, "input-" + i);
                results.add(pool.submit(() -> flow.run(input)));
            }
            for (int i = 0; i < results.size(); i++) {
                var result = results.get(i).get(5, TimeUnit.SECONDS);
                assertTrue(ids.add(result.runId()));
                assertTrue(result.failure().isEmpty());
                assertEquals(i, result.state().openIssues());
                assertEquals(new Review(i, "input-" + i), result.history().get(1));
                assertEquals(i == 0 ? "ready" : "hold", result.executedNodes().getLast());
            }
        }
    }
}
