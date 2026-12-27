package io.github.nondirectional.nonchain.agent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.PersonalDataPolicy.Operation.*;
import static io.github.nondirectional.nonchain.agent.PersonalTestContext.*;
import static io.github.nondirectional.nonchain.agent.VersionedText.Update.*;
import static org.junit.jupiter.api.Assertions.*;

class LongTermMemoryTest {
    private static final String DRINK = "drink";

    @Test
    void correctionsReplaceTheSourceAndForgettingCannotResurrectTheInitialVersion() {
        var memory = LongTermMemory.inMemory((ctx, op, key) -> true);
        var first = editor(HOME);
        var second = editor(new SessionKey(ALICE, "reader", "new"));
        assertEquals(VersionedText.missing(first, DRINK), memory.recall(second, DRINK));
        assertEquals(APPLIED, memory.remember(first, DRINK, 0, "绿茶"));
        var original = memory.recall(second, DRINK);
        assertEquals(new VersionedText.Content("绿茶", "home", first.runId()), original.content().orElseThrow());
        assertEquals(APPLIED, memory.remember(second, DRINK, 1, "红茶"));
        assertEquals(CONFLICT, memory.remember(first, DRINK, 1, "咖啡"));
        var corrected = memory.recall(first, DRINK);
        assertEquals(2, corrected.version());
        assertEquals(new VersionedText.Content("红茶", "new", second.runId()), corrected.content().orElseThrow());
        assertEquals("绿茶", original.content().orElseThrow().text());
        assertFalse((original.toString() + original.content()).contains("绿茶"));
        assertEquals(CONFLICT, memory.forget(first, DRINK, 1));
        assertEquals(APPLIED, memory.forget(first, DRINK, 2));
        var forgotten = memory.recall(second, DRINK);
        assertEquals(3, forgotten.version());
        assertTrue(forgotten.content().isEmpty());
        for (int stale = 0; stale < 3; stale++) {
            assertEquals(CONFLICT, memory.remember(second, DRINK, stale, "stale"));
        }
        assertEquals(APPLIED, memory.remember(second, DRINK, 3, "coffee"));
        assertEquals(4, memory.recall(first, DRINK).version());
        assertEquals(APPLIED, memory.forget(first, "empty", 0));
        assertEquals(CONFLICT, memory.remember(second, "empty", 0, "stale"));
        assertEquals(1, memory.recall(first, "empty").version());
    }

    @Test
    void scopeFieldsAreComparedSeparatelyAndNamesNeverSelectAFileOrAnotherOwner() {
        var store = LongTermMemory.inMemory((ctx, op, key) -> true);
        var scopes = List.of(HOME, new SessionKey(new RunIdentity("tenant", "bob"), "reader", "home"),
                new SessionKey(new RunIdentity("other", "alice"), "reader", "home"),
                new SessionKey(ALICE, "writer", "home"),
                new SessionKey(new RunIdentity("a:b", "c"), "d", "home"),
                new SessionKey(new RunIdentity("a", "b:c"), "d", "home"),
                new SessionKey(new RunIdentity("a", "b"), "c:d", "home"));
        for (int i = 0; i < scopes.size(); i++) {
            var ctx = editor(scopes.get(i));
            assertEquals(VersionedText.missing(ctx, DRINK), store.recall(ctx, DRINK));
            assertEquals(CONFLICT, store.forget(ctx, DRINK, 1));
            assertEquals(APPLIED, store.remember(ctx, DRINK, 0, "value-" + i));
        }
        for (int i = 0; i < scopes.size(); i++) {
            var ctx = editor(scopes.get(i));
            assertEquals("value-" + i, store.recall(ctx, DRINK).content().orElseThrow().text());
        }
        var ctx = editor(HOME);
        for (String invalid : List.of("", "a/b", "tenant:alice", "..", "a\\b", "%2e%2e", "x\ny")) {
            assertThrows(IllegalArgumentException.class, () -> store.recall(ctx, invalid));
            assertThrows(IllegalArgumentException.class, () -> store.remember(ctx, invalid, 0, "text"));
            assertThrows(IllegalArgumentException.class, () -> store.forget(ctx, invalid, 0));
        }
        assertThrows(IllegalArgumentException.class, () -> store.remember(ctx, DRINK, 1, "  "));
        assertThrows(IllegalArgumentException.class, () -> store.forget(ctx, DRINK, -1));
        assertThrows(IllegalArgumentException.class, () -> new VersionedText(ALICE, "reader", DRINK, 0,
                Optional.of(new VersionedText.Content("secret", "home", ctx.runId()))));
        assertThrows(IllegalArgumentException.class, () -> new VersionedText(ALICE, "reader", DRINK, -1,
                Optional.empty()));
        assertThrows(NullPointerException.class, () -> LongTermMemory.inMemory(null));
    }

    @Test
    void permitOnlyNamedOperationsAndRecheckAfterLookingUpPriorState() {
        var calls = new AtomicInteger();
        var forgets = new AtomicInteger();
        var memory = LongTermMemory.inMemory((ctx, op, key) -> switch (op) {
            case REMEMBER -> calls.incrementAndGet() == 1;
            case RECALL -> key.equals(DRINK);
            case FORGET -> {
                forgets.incrementAndGet();
                throw new IllegalArgumentException("secret-policy");
            }
            default -> throw new AssertionError();
        });
        var ctx = editor(HOME);
        assertEquals(DENIED, memory.remember(context(HOME, true, false), DRINK, 0, "ordinary"));
        assertEquals(DENIED, memory.remember(context(HOME, false, true), DRINK, 0, "public"));
        assertEquals(0, calls.get());
        assertEquals(DENIED, memory.remember(ctx, DRINK, 0, "blocked"));
        assertEquals(2, calls.get());
        assertEquals(DENIED, memory.remember(ctx, DRINK, 100, "blind"));
        assertEquals(2, calls.get(), "same handler stays denied");
        assertEquals(DENIED, memory.remember(editor(HOME), DRINK, 100, "blind"));
        assertEquals(3, calls.get());
        assertEquals(DENIED, memory.forget(editor(HOME), DRINK, 0));
        assertEquals(1, forgets.get());
        assertThrows(SecurityException.class, () -> memory.recall(ctx, DRINK));
        assertThrows(SecurityException.class, () -> memory.recall(editor(HOME), "other"));
        assertEquals(VersionedText.missing(ctx, DRINK), memory.recall(editor(HOME), DRINK));
    }

    @Test
    void concurrentConditionalWritesHaveOneWinnerWhoseProvenanceMatchesTheValue() throws Exception {
        var store = LongTermMemory.inMemory((ctx, op, name) -> true);
        var contexts = new ArrayList<ToolContext>();
        for (int i = 0; i < 8; i++) {
            contexts.add(editor(new SessionKey(ALICE, "reader", "session-" + i)));
        }
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int round = 0; round < 4; round++) {
                var gate = new CyclicBarrier(contexts.size());
                var futures = new ArrayList<Future<VersionedText.Update>>();
                long expected = round;
                for (var ctx : contexts) {
                    futures.add(pool.submit(() -> {
                        gate.await(5, TimeUnit.SECONDS);
                        return store.remember(ctx, DRINK, expected, "text-" + ctx.session().sessionId());
                    }));
                }
                var results = new ArrayList<VersionedText.Update>();
                for (var future : futures) {
                    results.add(future.get(5, TimeUnit.SECONDS));
                }
                assertEquals(1, results.stream().filter(APPLIED::equals).count());
                assertEquals(7, results.stream().filter(CONFLICT::equals).count());
                var winner = contexts.get(results.indexOf(APPLIED));
                var value = store.recall(contexts.getFirst(), DRINK);
                assertEquals(round + 1, value.version());
                assertEquals(new VersionedText.Content("text-" + winner.session().sessionId(),
                        winner.session().sessionId(), winner.runId()), value.content().orElseThrow());
            }
        }
    }
}
