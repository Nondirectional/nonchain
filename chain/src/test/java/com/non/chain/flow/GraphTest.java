package com.non.chain.flow;

import org.junit.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.Assert.*;

public class GraphTest {

    @Test
    public void shouldEmitAllEventTypes() {
        List<GraphEvent> events = new ArrayList<>();

        Graph graph = Graph.builder("test")
                .start("a")
                .addNode(new Node("a", state -> state.put("a", true)))
                .addNode(new Node("b", state -> state.put("b", true)))
                .addEdge(Edge.of("a", "b"))
                .addEdge(Edge.of("b", Graph.END))
                .onEvent(events::add)
                .build();

        GraphResult result = graph.run(new State());

        assertEquals(6, events.size());
        assertEquals(GraphEvent.Type.GRAPH_START, events.get(0).type());
        assertNull(events.get(0).node());

        assertEquals(GraphEvent.Type.NODE_START, events.get(1).type());
        assertEquals("a", events.get(1).node());

        assertEquals(GraphEvent.Type.NODE_END, events.get(2).type());
        assertEquals("a", events.get(2).node());

        assertEquals(GraphEvent.Type.NODE_START, events.get(3).type());
        assertEquals("b", events.get(3).node());

        assertEquals(GraphEvent.Type.NODE_END, events.get(4).type());
        assertEquals("b", events.get(4).node());

        assertEquals(GraphEvent.Type.GRAPH_END, events.get(5).type());
        assertNull(events.get(5).node());
        assertEquals(List.of("a", "b"), events.get(5).executedNodes());

        assertEquals(List.of("a", "b"), result.executedNodes());
    }

    @Test
    public void shouldWorkWithoutEventCallback() {
        Graph graph = Graph.builder("silent")
                .start("a")
                .addNode(new Node("a", state -> state.put("x", 42)))
                .addEdge(Edge.of("a", Graph.END))
                .build();

        GraphResult result = graph.run(new State());

        assertEquals(List.of("a"), result.executedNodes());
        assertEquals(Integer.valueOf(42), result.finalState().<Integer>get("x").orElseThrow());
    }

    @Test
    public void shouldProvideCorrectStateAtEachEvent() {
        List<GraphEvent> events = new ArrayList<>();

        Graph graph = Graph.builder("state-check")
                .start("a")
                .addNode(new Node("a", state -> state.put("step", 1)))
                .addNode(new Node("b", state -> state.put("step", 2)))
                .addEdge(Edge.of("a", "b"))
                .addEdge(Edge.of("b", Graph.END))
                .onEvent(events::add)
                .build();

        graph.run(new State());

        // GRAPH_START: initial state, no "step"
        assertFalse(events.get(0).state().has("step"));

        // NODE_START a: state unchanged
        assertFalse(events.get(1).state().has("step"));

        // NODE_END a: step=1
        assertEquals(Integer.valueOf(1), events.get(2).state().<Integer>get("step").orElseThrow());

        // NODE_START b: step=1 (state from previous node)
        assertEquals(Integer.valueOf(1), events.get(3).state().<Integer>get("step").orElseThrow());

        // NODE_END b: step=2
        assertEquals(Integer.valueOf(2), events.get(4).state().<Integer>get("step").orElseThrow());
    }

    @Test
    public void shouldHandleConditionalRouting() {
        List<GraphEvent> events = new ArrayList<>();

        Graph graph = Graph.builder("conditional")
                .start("start")
                .addNode(new Node("start", state -> state.put("flag", "right")))
                .addNode(new Node("left", state -> state.put("path", "L")))
                .addNode(new Node("right", state -> state.put("path", "R")))
                .addEdge(Edge.conditional("start", state ->
                        "right".equals(state.getOrDefault("flag", "")) ? "right" : "left"))
                .addEdge(Edge.of("left", Graph.END))
                .addEdge(Edge.of("right", Graph.END))
                .onEvent(events::add)
                .build();

        GraphResult result = graph.run(new State());

        // GRAPH_START + NODE_START/END start + NODE_START/END right + GRAPH_END
        assertEquals(6, events.size());
        assertEquals("right", events.get(4).node());
        assertEquals(List.of("start", "right"), events.get(5).executedNodes());
        assertEquals("R", result.finalState().<String>get("path").orElseThrow());
    }

    @Test
    public void shouldEmitErrorEventsOnNodeFailure() {
        List<GraphEvent> events = new ArrayList<>();

        Graph graph = Graph.builder("error-test")
                .start("a")
                .addNode(new Node("a", state -> { throw new RuntimeException("节点执行失败"); }))
                .addEdge(Edge.of("a", Graph.END))
                .onEvent(events::add)
                .build();

        try {
            graph.run(new State());
            fail("Should have thrown exception");
        } catch (RuntimeException e) {
            assertEquals("节点执行失败", e.getMessage());
        }

        // GRAPH_START + NODE_START + NODE_ERROR + GRAPH_ERROR + GRAPH_END
        assertEquals(5, events.size());

        assertEquals(GraphEvent.Type.GRAPH_START, events.get(0).type());

        assertEquals(GraphEvent.Type.NODE_START, events.get(1).type());
        assertEquals("a", events.get(1).node());

        assertEquals(GraphEvent.Type.NODE_ERROR, events.get(2).type());
        assertEquals("a", events.get(2).node());
        assertEquals("节点执行失败", events.get(2).error());
        assertNull(events.get(2).executedNodes());

        assertEquals(GraphEvent.Type.GRAPH_ERROR, events.get(3).type());
        assertNull(events.get(3).node());
        assertEquals("节点执行失败", events.get(3).error());

        assertEquals(GraphEvent.Type.GRAPH_END, events.get(4).type());
        assertNull(events.get(4).node());
        assertEquals(List.of(), events.get(4).executedNodes());
    }

    @Test
    public void shouldEmitErrorEventsOnEdgeRouteFailure() {
        List<GraphEvent> events = new ArrayList<>();

        Graph graph = Graph.builder("edge-error-test")
                .start("a")
                .addNode(new Node("a", state -> state.put("a", true)))
                .addEdge(Edge.conditional("a", state -> { throw new RuntimeException("路由失败"); }))
                .onEvent(events::add)
                .build();

        try {
            graph.run(new State());
            fail("Should have thrown exception");
        } catch (RuntimeException e) {
            assertEquals("路由失败", e.getMessage());
        }

        // GRAPH_START + NODE_START a + NODE_END a + NODE_ERROR a + GRAPH_ERROR + GRAPH_END
        assertEquals(6, events.size());

        assertEquals(GraphEvent.Type.GRAPH_START, events.get(0).type());

        assertEquals(GraphEvent.Type.NODE_START, events.get(1).type());
        assertEquals("a", events.get(1).node());

        assertEquals(GraphEvent.Type.NODE_END, events.get(2).type());
        assertEquals("a", events.get(2).node());

        assertEquals(GraphEvent.Type.NODE_ERROR, events.get(3).type());
        assertEquals("a", events.get(3).node());
        assertEquals("路由失败", events.get(3).error());

        assertEquals(GraphEvent.Type.GRAPH_ERROR, events.get(4).type());
        assertEquals("路由失败", events.get(4).error());

        assertEquals(GraphEvent.Type.GRAPH_END, events.get(5).type());
        // Node "a" executed successfully before edge route failure
        assertEquals(List.of("a"), events.get(5).executedNodes());
    }

    @Test
    public void shouldPropagateExceptionAfterErrorEvents() {
        List<GraphEvent> events = new ArrayList<>();
        RuntimeException expectedException = new RuntimeException("test error");

        Graph graph = Graph.builder("propagation-test")
                .start("a")
                .addNode(new Node("a", state -> { throw expectedException; }))
                .addEdge(Edge.of("a", Graph.END))
                .onEvent(events::add)
                .build();

        RuntimeException caught = null;
        try {
            graph.run(new State());
        } catch (RuntimeException e) {
            caught = e;
        }

        assertSame("Same exception should be propagated", expectedException, caught);
        assertEquals(5, events.size());
        assertEquals(GraphEvent.Type.GRAPH_END, events.get(4).type());
    }

    @Test
    public void shouldThrowWithoutCallbackOnError() {
        Graph graph = Graph.builder("no-callback-error")
                .start("a")
                .addNode(new Node("a", state -> { throw new RuntimeException("fail"); }))
                .addEdge(Edge.of("a", Graph.END))
                .build();

        try {
            graph.run(new State());
            fail("Should have thrown exception");
        } catch (RuntimeException e) {
            assertEquals("fail", e.getMessage());
        }
    }

    @Test
    public void shouldEmitErrorWhenNodeNotFound() {
        List<GraphEvent> events = new ArrayList<>();

        Graph graph = Graph.builder("missing-node")
                .start("a")
                .addNode(new Node("a", state -> state.put("a", true)))
                .addEdge(Edge.of("a", "b"))
                .onEvent(events::add)
                .build();

        try {
            graph.run(new State());
            fail("Should have thrown exception");
        } catch (IllegalStateException e) {
            assertEquals("未找到节点: b", e.getMessage());
        }

        // GRAPH_START + NODE_START a + NODE_END a + NODE_ERROR b + GRAPH_ERROR + GRAPH_END
        assertEquals(6, events.size());

        assertEquals(GraphEvent.Type.NODE_ERROR, events.get(3).type());
        assertEquals("b", events.get(3).node());
        assertEquals("未找到节点: b", events.get(3).error());

        assertEquals(GraphEvent.Type.GRAPH_ERROR, events.get(4).type());
        assertEquals("未找到节点: b", events.get(4).error());

        assertEquals(GraphEvent.Type.GRAPH_END, events.get(5).type());
        assertEquals(List.of("a"), events.get(5).executedNodes());
    }

    @Test
    public void shouldRejectNonPositiveMaxSteps() {
        try {
            Graph.builder("zero-max-steps").maxSteps(0);
            fail("maxSteps=0 应被拒绝");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("maxSteps"));
            assertTrue(e.getMessage().contains("0"));
        }

        try {
            Graph.builder("negative-max-steps").maxSteps(-3);
            fail("maxSteps 为负数应被拒绝");
        } catch (IllegalArgumentException e) {
            assertTrue(e.getMessage().contains("maxSteps"));
            assertTrue(e.getMessage().contains("-3"));
        }
    }

    @Test
    public void shouldStopSelfLoopAtMaxStepsAndEmitErrorSequence() {
        List<GraphEvent> events = new ArrayList<>();
        List<Integer> executions = new ArrayList<>();
        Graph graph = Graph.builder("bounded-loop")
                .start("loop")
                .addNode(new Node("loop", state -> {
                    int count = state.getOrDefault("count", 0) + 1;
                    executions.add(count);
                    return state.put("count", count);
                }))
                .addEdge(Edge.of("loop", "loop"))
                .maxSteps(2)
                .onEvent(events::add)
                .build();

        IllegalStateException caught = null;
        try {
            graph.run(new State());
            fail("自循环超过上限应抛异常");
        } catch (IllegalStateException e) {
            caught = e;
        }

        assertNotNull(caught);
        assertTrue(caught.getMessage().contains("2"));
        assertTrue(caught.getMessage().contains("loop"));
        assertEquals(List.of(1, 2), executions);
        assertEquals(8, events.size());

        assertEquals(GraphEvent.Type.GRAPH_START, events.get(0).type());
        assertEquals(GraphEvent.Type.NODE_START, events.get(1).type());
        assertEquals("loop", events.get(1).node());
        assertEquals(GraphEvent.Type.NODE_END, events.get(2).type());
        assertEquals(GraphEvent.Type.NODE_START, events.get(3).type());
        assertEquals(GraphEvent.Type.NODE_END, events.get(4).type());
        assertEquals(GraphEvent.Type.NODE_ERROR, events.get(5).type());
        assertEquals("loop", events.get(5).node());
        assertEquals(caught.getMessage(), events.get(5).error());
        assertEquals(GraphEvent.Type.GRAPH_ERROR, events.get(6).type());
        assertEquals(caught.getMessage(), events.get(6).error());
        assertEquals(GraphEvent.Type.GRAPH_END, events.get(7).type());
        assertEquals(List.of("loop", "loop"), events.get(7).executedNodes());
        assertEquals(Integer.valueOf(2), events.get(7).state().<Integer>get("count").orElseThrow());
    }

    @Test
    public void shouldCompleteLoopAtExactMaxStepsAndResetPerRun() {
        List<GraphEvent> events = new ArrayList<>();
        Graph graph = Graph.builder("exact-loop")
                .start("loop")
                .addNode(new Node("loop", state -> {
                    int count = state.getOrDefault("count", 0) + 1;
                    return state.put("count", count);
                }))
                .addEdge(Edge.conditional("loop", state ->
                        state.getOrDefault("count", 0) < 3 ? "loop" : Graph.END))
                .maxSteps(3)
                .onEvent(events::add)
                .build();

        GraphResult first = graph.run(new State());
        assertEquals(List.of("loop", "loop", "loop"), first.executedNodes());
        assertEquals(Integer.valueOf(3), first.finalState().<Integer>get("count").orElseThrow());
        assertEquals(8, events.size());
        assertEquals(GraphEvent.Type.GRAPH_END, events.get(7).type());
        assertFalse(events.stream().anyMatch(event ->
                event.type() == GraphEvent.Type.NODE_ERROR || event.type() == GraphEvent.Type.GRAPH_ERROR));

        events.clear();
        GraphResult second = graph.run(new State());
        assertEquals(List.of("loop", "loop", "loop"), second.executedNodes());
        assertEquals(Integer.valueOf(3), second.finalState().<Integer>get("count").orElseThrow());
        assertEquals(8, events.size());
        assertEquals(GraphEvent.Type.GRAPH_END, events.get(7).type());
    }

    @Test
    public void shouldReportPendingNodeWhenLimitReached() {
        List<GraphEvent> events = new ArrayList<>();
        List<String> executed = new ArrayList<>();
        Graph graph = Graph.builder("pending-node-limit")
                .start("a")
                .addNode(new Node("a", state -> {
                    executed.add("a");
                    return state.put("a", true);
                }))
                .addNode(new Node("b", state -> {
                    executed.add("b");
                    return state.put("b", true);
                }))
                .addEdge(Edge.of("a", "b"))
                .addEdge(Edge.of("b", Graph.END))
                .maxSteps(1)
                .onEvent(events::add)
                .build();

        IllegalStateException caught = null;
        try {
            graph.run(new State());
            fail("执行下一步前应触发步数上限");
        } catch (IllegalStateException e) {
            caught = e;
        }

        assertNotNull(caught);
        assertTrue(caught.getMessage().contains("1"));
        assertTrue(caught.getMessage().contains("b"));
        assertEquals(List.of("a"), executed);
        assertEquals(6, events.size());
        assertEquals(GraphEvent.Type.NODE_ERROR, events.get(3).type());
        assertEquals("b", events.get(3).node());
        assertEquals(GraphEvent.Type.GRAPH_ERROR, events.get(4).type());
        assertEquals(GraphEvent.Type.GRAPH_END, events.get(5).type());
        assertEquals(List.of("a"), events.get(5).executedNodes());
    }
}
