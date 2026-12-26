package io.github.nondirectional.nonchain.testkit;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

/**
 * Records immutable events in arrival order. Snapshots copy the list, not the event objects.
 * Assertion messages contain counts and positions only.
 */
public final class EventRecorder<E> implements Consumer<E> {
    private final List<E> events = new ArrayList<>();

    @Override
    public void accept(E event) {
        synchronized (events) {
            events.add(Objects.requireNonNull(event, "event"));
        }
    }

    public List<E> snapshot() {
        synchronized (events) {
            return List.copyOf(events);
        }
    }

    public int count() {
        synchronized (events) {
            return events.size();
        }
    }

    public void assertCount(int expected) {
        checkCount(expected, count());
    }

    public void assertSequence(List<? extends E> expected) {
        var actual = snapshot();
        checkCount(expected.size(), actual.size());
        for (int i = 0; i < actual.size(); i++) {
            if (!Objects.equals(expected.get(i), actual.get(i))) {
                throw new AssertionError("Unexpected event at index " + i);
            }
        }
    }

    private static void checkCount(int expected, int actual) {
        if (expected != actual) {
            throw new AssertionError("Expected " + expected + " events, got " + actual);
        }
    }
}
