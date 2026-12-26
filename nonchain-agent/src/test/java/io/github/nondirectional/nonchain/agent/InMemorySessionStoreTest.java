package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ImagePart;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.TextPart;
import io.github.nondirectional.nonchain.model.ToolCall;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class InMemorySessionStoreTest {
    private static final RunIdentity ALICE = new RunIdentity("tenant", "alice");
    private static final SessionKey HOME = new SessionKey(ALICE, "bot", "home");

    @Test
    void anUnknownSessionIsEmptyAndAllFourComponentsSeparateKeysWithoutConcatenation() {
        var store = new InMemorySessionStore();
        var keys = List.of(HOME, new SessionKey(ALICE, "bot", "new"),
                new SessionKey(new RunIdentity("tenant", "bob"), "bot", "home"),
                new SessionKey(new RunIdentity("other", "alice"), "bot", "home"),
                new SessionKey(ALICE, "other", "home"),
                new SessionKey(ALICE, "bot:beta", "trip"), new SessionKey(ALICE, "bot", "beta:trip"),
                new SessionKey(new RunIdentity("a:b", "c"), "bot", "home"),
                new SessionKey(new RunIdentity("a", "b:c"), "bot", "home"));
        for (int i = 0; i < keys.size(); i++) {
            var key = keys.get(i);
            assertEquals(Session.empty(key), store.load(key));
            assertEquals(1, store.append(key, 0, List.of(Message.user("private-" + i))));
        }
        for (int i = 0; i < keys.size(); i++) {
            var current = store.load(keys.get(i));
            assertEquals(keys.get(i), current.key());
            assertEquals(List.of(Message.user("private-" + i)), current.transcript().entries());
            assertFalse((current.toString() + current.transcript() + current.key()).contains("private-"));
        }
        var equivalent = new SessionKey(new RunIdentity("tenant", "alice"), "bot", "home");
        assertEquals(store.load(HOME), store.load(equivalent));
    }

    @Test
    void clearingOnlyThisKeyPreservesOlderSnapshotsAndInvalidatesStaleVersions() {
        var store = new InMemorySessionStore();
        var other = new SessionKey(ALICE, "bot", "other");
        store.append(HOME, 0, List.of(Message.user("first")));
        store.append(other, 0, List.of(Message.user("second")));
        var snapshot = store.load(HOME);
        var untouched = store.load(other);
        assertThrows(SessionConflictException.class, () -> store.clear(HOME, 0));
        assertEquals(snapshot, store.load(HOME));
        assertEquals(2, store.clear(HOME, snapshot.version()));
        assertEquals(List.of(), store.load(HOME).transcript().entries());
        assertEquals(List.of(Message.user("first")), snapshot.transcript().entries());
        assertEquals(untouched, store.load(other));
        assertThrows(SessionConflictException.class, () ->
                store.append(HOME, snapshot.version(), List.of(Message.user("stale"))));
        assertThrows(SessionConflictException.class, () ->
                store.append(HOME, 0, List.of(Message.user("resurrected"))));
        assertEquals(3, store.append(HOME, 2, List.of(Message.user("fresh"))));
        assertEquals(List.of(Message.user("fresh")), store.load(HOME).transcript().entries());
        var empty = new SessionKey(ALICE, "bot", "not-yet-started");
        assertEquals(1, store.clear(empty, 0));
        assertThrows(SessionConflictException.class, () -> store.append(empty, 0, List.of(Message.user("late"))));
    }

    @Test
    void batchInputsAndReturnedHistoryCannotMutateStoredMessagesOrImages() {
        var store = new InMemorySessionStore();
        var bytes = new byte[]{1, 2, 3};
        var message = Message.user(new TextPart("private-input"), ImagePart.of("image/png", bytes));
        var batch = new ArrayList<>(List.of(message, Message.assistant("private-answer")));
        store.append(HOME, 0, batch);
        bytes[0] = 9;
        batch.clear();
        var original = store.load(HOME).transcript().entries();
        assertThrows(UnsupportedOperationException.class, () -> original.add(Message.assistant("extra")));
        var copy = new ArrayList<>(original);
        copy.add(Message.assistant("extra"));
        ((ImagePart) original.getFirst().parts().getLast()).bytes()[1] = 8;
        var again = store.load(HOME).transcript().entries();
        assertEquals(List.of(message, Message.assistant("private-answer")), again);
        assertArrayEquals(new byte[]{1, 2, 3}, ((ImagePart) again.getFirst().parts().getLast()).bytes());
    }

    @Test
    void rejectsMalformedBatchesBeforeChangingHistoryOrVersion() {
        var store = new InMemorySessionStore();
        var calls = Message.assistant("", List.of(new ToolCall("one", "lookup", "{}"),
                new ToolCall("two", "lookup", "{}")));
        var one = Message.toolResult("one", "ok");
        var two = Message.toolResult("two", "ok");
        store.append(HOME, 0, List.of(Message.user("go"), calls, one, two));
        var before = store.load(HOME);
        for (var invalid : List.of(List.<Message>of(), List.of(Message.system("private-system")), List.of(one),
                List.of(calls), List.of(calls, one), List.of(calls, two, one), List.of(calls, one, one),
                List.of(calls, Message.user("interrupt"), one, two), List.of(calls, one, two, two))) {
            var error = assertThrows(IllegalArgumentException.class, () -> store.append(HOME, 1, invalid));
            assertFalse(error.toString().contains("private-"));
            assertEquals(before, store.load(HOME));
        }
        assertThrows(IllegalArgumentException.class, () -> store.append(HOME, -1, List.of(Message.user("never"))));
        assertThrows(IllegalArgumentException.class, () -> store.clear(HOME, -1));
        assertThrows(NullPointerException.class, () -> store.load(null));
        assertThrows(NullPointerException.class, () -> store.append(HOME, 1, null));
        assertEquals(before, store.load(HOME));
    }

    @Test
    void appendExtendsRatherThanReplacesAndAnOldVersionCannotChangeTheBatch() {
        var store = new InMemorySessionStore();
        var first = List.of(Message.user("one"), Message.assistant("first"));
        var second = List.of(Message.user("two"), Message.assistant("second"));
        var stale = store.load(HOME);
        assertEquals(1, store.append(HOME, stale.version(), first));
        var afterFirst = store.load(HOME);
        assertEquals(first, afterFirst.transcript().entries());
        assertThrows(SessionConflictException.class, () -> store.append(HOME, stale.version(), second));
        assertEquals(afterFirst, store.load(HOME));
        assertEquals(2, store.append(HOME, afterFirst.version(), second));
        assertEquals(List.of(first.getFirst(), first.getLast(), second.getFirst(), second.getLast()),
                store.load(HOME).transcript().entries());
        assertThrows(SessionConflictException.class, () -> store.append(HOME, afterFirst.version(), second));
        assertEquals(2, store.load(HOME).version());
        assertEquals(first, afterFirst.transcript().entries());
    }
}
