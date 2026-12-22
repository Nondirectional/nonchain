package com.non.chain.flow;

import com.non.chain.trace.InMemoryTraceStore;
import com.non.chain.trace.Span;
import com.non.chain.trace.SpanAttributes;
import org.junit.Test;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.Dictionary;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Queue;
import java.util.Set;
import java.util.Vector;

import static org.junit.Assert.*;

public class StateSnapshotTest {

    @Test
    public void laterMutationsDoNotChangeEventsHistoryOrTrace() {
        List<String> items = new ArrayList<>(List.of("initial"));
        State state = new State().put("items", items);
        List<GraphEvent> events = new ArrayList<>();
        InMemoryTraceStore store = new InMemoryTraceStore();
        Graph graph = Graph.builder("snapshot")
                .start("first")
                .addNode(new Node("first", s -> append(s, "one")))
                .addNode(new Node("second", s -> append(s, "two")))
                .addEdge(Edge.of("first", "second"))
                .traceStore(store)
                .onEvent(events::add)
                .build();

        GraphResult result = graph.run(state);
        assertSame(state, result.finalState());
        items.add("after run");

        List<String> before = List.of("initial");
        List<String> middle = List.of("initial", "one");
        List<String> after = List.of("initial", "one", "two");
        assertEquals(before, events.get(0).state().get("items").get());
        assertEquals(middle, events.get(2).state().get("items").get());
        assertEquals(after, events.get(events.size() - 1).state().get("items").get());
        assertEquals(before, result.history().get(0).get("items").get());
        assertEquals(middle, result.history().get(1).get("items").get());
        assertEquals(after, result.history().get(2).get("items").get());

        Span first = store.getTrace(result.runtimeId()).orElseThrow().spans().stream()
                .filter(span -> "first".equals(span.name())).findFirst().orElseThrow();
        assertEquals(Map.of("items", before), first.attributes().get(SpanAttributes.STATE_IN));
        assertEquals(Map.of("items", middle), first.attributes().get(SpanAttributes.STATE_OUT));
    }

    private static State append(State state, String item) {
        state.<List<String>>get("items").orElseThrow().add(item);
        return state;
    }

    @Test
    public void copiesContainersAndPreservesSharedReferencesWithinEachSnapshot() {
        float[] vector = {1, 2};
        Object opaque = new Object();
        Set<String> tags = new LinkedHashSet<>(List.of("red", "blue"));
        Object[] values = {vector, tags, opaque, null};
        State state = new State().put("nested", Map.of("values", values)).put("shared", vector);
        State snapshot = new State(state);
        vector[0] = 42;
        tags.clear();
        values[2] = null;

        Object[] copied = snapshot.<Map<String, Object[]>>get("nested").orElseThrow().get("values");
        assertArrayEquals(new float[]{1, 2}, (float[]) copied[0], 0);
        assertSame(copied[0], snapshot.get("shared").get());
        assertEquals(List.of("red", "blue"), new ArrayList<>((Set<?>) copied[1]));
        assertSame(opaque, copied[2]);
        assertNull(copied[3]);
    }

    @Test
    public void arraysCanHoldSnapshotsWithADifferentContainerType() {
        Properties properties = new Properties();
        properties.setProperty("value", "before");
        Dictionary<?, ?>[] values = {properties};
        State initial = new State().put("values", values)
                .put("matrix", new Dictionary<?, ?>[][] {values});
        Object[] snapshot = (Object[]) initial.data().get("values");

        Graph graph = Graph.builder("typed array").start("change")
                .addNode(new Node("change", s -> {
                    properties.setProperty("value", "after");
                    return s;
                })).build();
        State before = graph.run(initial).history().get(0);
        Object[] row = before.<Object[]>get("values").orElseThrow();
        Object[] matrix = before.<Object[]>get("matrix").orElseThrow();
        assertSame(row, matrix[0]);
        assertEquals(Map.of("value", "before"), row[0]);
        assertEquals(Map.of("value", "before"), snapshot[0]);
    }

    @Test(timeout = 5000)
    public void sharedArrayLevelsAreVisitedOnceAndCyclesArePreserved() {
        Serializable[][] root = new Serializable[0][];
        for (int i = 0; i < 30; i++) {
            root = new Serializable[][] {root, root};
        }
        Serializable[][] cycle = new Serializable[1][];
        cycle[0] = cycle;

        State copy = new State(new State().put("root", root).put("cycle", cycle));
        Object[] level = copy.<Object[]>get("root").orElseThrow();
        assertNotSame(root, level);
        for (int i = 0; i < 30; i++) {
            assertSame(level[0], level[1]);
            level = (Object[]) level[0];
        }
        assertEquals(0, level.length);
        Object[] copiedCycle = copy.<Object[]>get("cycle").orElseThrow();
        assertNotSame(cycle, copiedCycle);
        assertSame(copiedCycle, copiedCycle[0]);
    }

    @Test
    public void copiesCyclesAndArraysOfConcreteLists() {
        List<Object> cycle = new ArrayList<>();
        cycle.add(cycle);
        Vector<?>[] lists = {new Vector<>(List.of("one"))};
        Serializable[][] matrix = {lists};
        Queue<?>[] queues = {new LinkedList<>(List.of("two"))};
        Map<String, Object> snapshot = new State().put("cycle", cycle)
                .put("lists", lists).put("queues", queues).put("matrix", matrix).data();
        List<?> copy = (List<?>) snapshot.get("cycle");
        assertNotSame(cycle, copy);
        assertSame(copy, copy.get(0));
        lists[0].clear();
        queues[0].clear();
        assertEquals(List.of("one"), ((List<?>[]) snapshot.get("lists"))[0]);
        assertSame(snapshot.get("lists"), ((Object[][]) snapshot.get("matrix"))[0]);
        assertEquals("two", ((Queue<?>[]) snapshot.get("queues"))[0].element());
    }
}
