package io.github.nondirectional.nonchain.workflow;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.IdentityHashMap;
import java.util.LinkedHashSet;
import java.util.LinkedList;
import java.util.List;
import java.util.Map;
import java.util.Properties;
import java.util.Queue;
import java.util.Set;
import java.util.Vector;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.workflow.WorkflowFailure.Code.SNAPSHOT_FAILED;
import static org.junit.jupiter.api.Assertions.*;

class StateSnapshotTest {
    @Test
    void laterMutationsDoNotChangeEventsHistoryOrTrace() {
        var state = new ArrayList<>(List.of("initial"));
        var events = new ArrayList<WorkflowEvent<List<String>>>();
        var traces = new ArrayList<WorkflowTrace<List<String>>>();
        var result = Workflow.<List<String>>builder().startAt("first")
                .step("first", s -> append(s, "one")).route("first", s -> "second")
                .step("second", s -> append(s, "two")).end("second")
                .snapshot(ArrayList::new).onEvent(events::add).traceTo(traces::add)
                .redactState(s -> s).build().run(state, WorkflowTrace.Recording.ALLOW_STATE);
        assertSame(state, result.state());
        state.add("after run");
        var before = List.of("initial");
        var middle = List.of("initial", "one");
        var after = List.of("initial", "one", "two");
        assertEquals(before, events.getFirst().state().orElseThrow());
        assertEquals(middle, events.get(2).state().orElseThrow());
        assertEquals(after, events.getLast().state().orElseThrow());
        assertEquals(List.of(before, middle, after), result.history());
        var first = traces.getFirst().nodes().getFirst();
        assertEquals(before, first.input().orElseThrow());
        assertEquals(middle, first.output().orElseThrow());
        result.history().get(1).clear();
        assertEquals(middle, first.output().orElseThrow());
        first.output().orElseThrow().clear();
        assertEquals(middle, traces.getFirst().nodes().getLast().input().orElseThrow());
        assertEquals(middle, events.get(2).state().orElseThrow());
    }

    private static List<String> append(List<String> state, String text) {
        state.add(text);
        return state;
    }

    record Payload(Map<String, Object[]> nested, float[] shared) {
        Payload copy() {
            var values = nested.get("values").clone();
            var vector = shared.clone();
            values[0] = vector;
            values[1] = new LinkedHashSet<>((Set<?>) values[1]);
            return new Payload(Map.of("values", values), vector);
        }
    }

    @Test
    void copiesContainersAndPreservesSharedReferencesWithinEachSnapshot() {
        var vector = new float[]{1, 2};
        var tags = new LinkedHashSet<>(List.of("red", "blue"));
        var opaque = new Object();
        var values = new Object[]{vector, tags, opaque, null};
        var state = new Payload(Map.of("values", values), vector);
        var result = Workflow.<Payload>builder().startAt("keep").step("keep", s -> s)
                .end("keep").snapshot(Payload::copy).build().run(state);
        vector[0] = 42;
        tags.clear();
        values[2] = null;
        for (var item : result.history()) {
            var copied = item.nested().get("values");
            assertArrayEquals(new float[]{1, 2}, (float[]) copied[0]);
            assertSame(copied[0], item.shared());
            assertEquals(List.of("red", "blue"), new ArrayList<>((Set<?>) copied[1]));
            assertSame(opaque, copied[2]);
            assertNull(copied[3]);
        }
        assertNotSame(result.history().getFirst().shared(), result.history().getLast().shared());
    }

    record Grid(Object[] row, Object[][] matrix) {
        Grid copy() {
            Object[] copied = {Map.copyOf((Map<?, ?>) row[0])};
            return new Grid(copied, new Object[][]{copied});
        }
    }

    @Test
    void arraysCanHoldSnapshotsWithADifferentContainerType() {
        var properties = new Properties();
        properties.setProperty("value", "before");
        var row = new Properties[]{properties};
        var result = Workflow.<Grid>builder().startAt("change").snapshot(Grid::copy)
                .step("change", s -> {
                    properties.setProperty("value", "after");
                    return s;
                }).end("change").build().run(new Grid(row, new Properties[][]{row}));
        var before = result.history().getFirst();
        assertSame(before.row(), before.matrix()[0]);
        assertEquals(Map.of("value", "before"), before.row()[0]);
        assertEquals(Map.of("value", "after"), result.history().getLast().row()[0]);
        assertFalse(before.row()[0] instanceof Properties);
    }

    private static Object[] copyArray(Object[] array, Map<Object[], Object[]> seen) {
        if (seen.containsKey(array)) {
            return seen.get(array);
        }
        var copy = new Object[array.length];
        seen.put(array, copy);
        for (int i = 0; i < array.length; i++) {
            copy[i] = array[i] instanceof Object[] child ? copyArray(child, seen) : array[i];
        }
        return copy;
    }

    @Test
    @Timeout(5)
    void sharedArrayLevelsAreVisitedOnceAndCyclesArePreserved() {
        Object[] root = {};
        for (int i = 0; i < 30; i++) {
            root = new Object[][]{root, root};
        }
        var cycle = new Object[1];
        cycle[0] = cycle;
        var observations = new ArrayList<Integer>();
        var result = Workflow.<Object[]>builder().startAt("keep").step("keep", s -> s).end("keep")
                .snapshot(s -> {
                    var seen = new IdentityHashMap<Object[], Object[]>();
                    var copy = copyArray(s, seen);
                    observations.add(seen.size());
                    return copy;
                }).build().run(new Object[]{root, cycle});
        assertEquals(List.of(33, 33), observations);
        for (var snapshot : result.history()) {
            var level = (Object[]) snapshot[0];
            assertNotSame(root, level);
            for (int i = 0; i < 30; i++) {
                assertSame(level[0], level[1]);
                level = (Object[]) level[0];
            }
            assertEquals(0, level.length);
            assertNotSame(cycle, snapshot[1]);
            assertSame(snapshot[1], ((Object[]) snapshot[1])[0]);
        }
    }

    record Containers(List<Object> cycle, List<?>[] lists, Queue<?>[] queues, Object[][] matrix) {
        Containers copy() {
            var self = new ArrayList<>();
            for (var value : cycle) {
                self.add(value == cycle ? self : value);
            }
            List<?>[] rows = {List.copyOf(lists[0])};
            return new Containers(self, rows, new Queue<?>[]{new LinkedList<>(queues[0])}, new Object[][]{rows});
        }
    }

    @Test
    void copiesCyclesAndArraysOfConcreteLists() {
        var cycle = new ArrayList<>();
        cycle.add(cycle);
        Vector<?>[] lists = {new Vector<>(List.of("one"))};
        Queue<?>[] queues = {new LinkedList<>(List.of("two"))};
        var initial = new Containers(cycle, lists, queues, new Object[][]{lists});
        var result = Workflow.<Containers>builder().startAt("keep").step("keep", s -> s)
                .end("keep").snapshot(Containers::copy).build().run(initial);
        lists[0].clear();
        queues[0].clear();
        var snapshot = result.history().getFirst();
        assertNotSame(cycle, snapshot.cycle());
        assertSame(snapshot.cycle(), snapshot.cycle().getFirst());
        assertEquals(List.of("one"), snapshot.lists()[0]);
        assertSame(snapshot.lists(), snapshot.matrix()[0]);
        assertEquals("two", snapshot.queues()[0].element());
    }

    @Test
    void snapshotFailureRetainsCompletedWorkAndStopsBeforeRouting() {
        for (boolean atStart : List.of(true, false)) {
            var calls = new AtomicInteger();
            var routes = new AtomicInteger();
            var events = new ArrayList<WorkflowEvent<Integer>>();
            var result = Workflow.<Integer>builder().startAt("step")
                    .step("step", n -> calls.incrementAndGet())
                    .route("step", n -> {
                        routes.incrementAndGet();
                        return Workflow.END;
                    }).snapshot(n -> {
                        if (atStart || n > 0) {
                            throw new IllegalStateException("private snapshot failure");
                        }
                        return n;
                    }).onEvent(events::add).build().run(0);
            WorkflowFailureTest.checkFailure(result, events, "step", SNAPSHOT_FAILED);
            assertEquals(0, routes.get());
            assertEquals(atStart ? 0 : 1, calls.get());
            assertEquals(atStart ? List.of() : List.of("step"), result.executedNodes());
            assertEquals(atStart ? List.of() : List.of(0), result.history());
            assertTrue(events.getLast().state().isEmpty());
        }
    }
}
