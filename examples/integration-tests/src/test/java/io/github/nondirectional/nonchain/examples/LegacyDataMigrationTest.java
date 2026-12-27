package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ToolCall;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executors;

import static io.github.nondirectional.nonchain.examples.LegacyDataMigration.*;
import static io.github.nondirectional.nonchain.examples.LegacyDataMigration.Visibility.*;
import static org.junit.jupiter.api.Assertions.*;

class LegacyDataMigrationTest {
    private static final String SOURCE = "export-private";
    private static final SessionKey KEY = new SessionKey(new RunIdentity("org", "alice"), "office", "home");
    private static final String LEGACY = "{\"role\":\"user\",\"content\":\"旧消息\"}";
    private static final String VISIBLE = """
            {"role":"assistant","content":"已收到","llmVisible":true}""";
    private static final String CALL = """
            {"role":"assistant","llmVisible":true,"toolCalls":[
              {"id":"a","name":"weather","arguments":"{ \\"city\\": \\"杭州\\" }"},
              {"id":"b","name":"time","arguments":"{}"}]}""";
    private static final String FIRST = """
            {"role":"tool","content":"晴","toolCallId":"a","llmVisible":true}""";
    private static final String SECOND = """
            {"role":"tool","content":"下午","toolCallId":"b","llmVisible":true}""";
    private static final ReviewedRow CHECKED = new ReviewedRow(LEGACY, CONFIRMED_MISSING);
    private static final ReviewedRow ANSWER = new ReviewedRow(VISIBLE, DECLARED_VISIBLE);
    private final InMemorySessionStore store = new InMemorySessionStore();

    // CSV 383 reuses the old input. A separate host review now replaces the old implicit true.
    @Test
    void testDeserializeLegacyJsonDefaultsToLlmVisible() {
        var batch = new Export(SOURCE, List.of(LEGACY));
        assertThrows(IllegalArgumentException.class, () -> TranscriptCodec.decodeMessage(LEGACY));
        reject(KEY, batch, null);
        reject(KEY, batch, review(new ReviewedRow(LEGACY, UNRESOLVED)));
        reject(KEY, batch, review(new ReviewedRow(LEGACY, DECLARED_VISIBLE)));
        assertEquals(1, importInto(store, KEY, batch, review(CHECKED)));
        assertEquals(List.of(Message.user("旧消息")), store.load(KEY).transcript().entries());
    }

    @Test
    void sourceAndAllFourTargetComponentsMustAgreeWithTheIndependentReview() {
        var batch = new Export(SOURCE, List.of(LEGACY));
        reject(KEY, new Export("different", List.of(LEGACY)), review(CHECKED));
        for (var wrong : List.of(
                new SessionKey(new RunIdentity("other", "alice"), "office", "home"),
                new SessionKey(new RunIdentity("org", "bob"), "office", "home"),
                new SessionKey(KEY.identity(), "other", "home"),
                new SessionKey(KEY.identity(), "office", "other"))) {
            reject(wrong, batch, review(CHECKED));
        }
        assertThrows(IllegalArgumentException.class, () -> new Export(" ", List.of(LEGACY)));
        assertThrows(IllegalArgumentException.class, () -> new Review(" ", KEY, List.of(CHECKED)));
        reject(KEY, new Export(SOURCE, List.of()), review());
    }

    @Test
    void reviewIsBoundToEveryRowInOrderAndBothListsAreSnapshots() {
        var originals = new ArrayList<>(List.of(LEGACY, VISIBLE));
        var checks = new ArrayList<>(List.of(CHECKED, ANSWER));
        var batch = new Export(SOURCE, originals);
        var approval = new Review(SOURCE, KEY, checks);
        originals.clear();
        checks.clear();
        for (var changed : List.of(List.of(LEGACY), List.of(VISIBLE, LEGACY),
                List.of(LEGACY, VISIBLE, VISIBLE), List.of(LEGACY, VISIBLE.replace("已收到", "其他用户的数据")),
                List.of(LEGACY + " ", VISIBLE))) {
            reject(KEY, new Export(SOURCE, changed), approval);
        }
        reject(KEY, batch, review(CHECKED, new ReviewedRow(VISIBLE, UNRESOLVED)));
        reject(KEY, batch, review(CHECKED, new ReviewedRow(VISIBLE, CONFIRMED_MISSING)));
        assertEquals(1, importInto(store, KEY, batch, approval));
        assertEquals(List.of(Message.user("旧消息"), Message.assistant("已收到")),
                store.load(KEY).transcript().entries());
    }

    @Test
    void ambiguousOrMalformedRowsAbortTheWholeBatchEvenWhenReviewed() {
        for (String raw : List.of(
                VISIBLE.replace("true", "false"), VISIBLE.replace("true", "null"),
                VISIBLE.replace("true", "\"true\""), VISIBLE.replace("true", "1"),
                VISIBLE.replace("true", "false,\"llmVisible\":true"),
                VISIBLE.replace("true", "true,\"kind\":\"note\""),
                VISIBLE.replace("true", "true,\"kind\":null"),
                VISIBLE.replace("true", "true,\"version\":1"),
                VISIBLE.replace("true", "true,\"tenant\":\"org\""),
                VISIBLE.replace("assistant", "system"), VISIBLE.replace("assistant", "note"),
                VISIBLE.replace("\"已收到\"", "null"), VISIBLE.replace("\"已收到\"", "37"),
                VISIBLE.replace("\"已收到\"", "{}"), VISIBLE.replace("assistant", "tool"),
                VISIBLE + " null", VISIBLE + VISIBLE, "[]", "null", "", "{private",
                "{\"role\":\"user\",\"contentParts\":[{\"type\":\"text\",\"text\":\"旧\"}],\"llmVisible\":true}")) {
            reject(KEY, new Export(SOURCE, List.of(LEGACY, raw)), review(CHECKED, new ReviewedRow(raw, DECLARED_VISIBLE)));
        }
        String note = LEGACY.replace("}", ",\"kind\":\"note\"}");
        reject(KEY, new Export(SOURCE, List.of(note)), review(new ReviewedRow(note, CONFIRMED_MISSING)));
    }

    @Test
    void numericLiteralsNeverBecomeTextWhenReencoded() {
        for (var rows : List.of(
                List.of(VISIBLE.replace("\"已收到\"", "1e400")),
                List.of(CALL.replace("\"weather\"", "-1e400"), FIRST, SECOND),
                List.of(CALL.replace("\"{}\"", "1e400"), FIRST, SECOND),
                List.of(CALL.replace("\"a\"", "1e400"), FIRST.replace("\"a\"", "\"Infinity\""), SECOND),
                List.of(CALL.replace("\"a\"", "\"Infinity\""), FIRST.replace("\"a\"", "1e400"), SECOND))) {
            var approved = rows.stream().map(raw -> new ReviewedRow(raw, DECLARED_VISIBLE)).toList();
            reject(KEY, new Export(SOURCE, rows), new Review(SOURCE, KEY, approved));
        }
        var quoted = VISIBLE.replace("已收到", "Infinity");
        assertEquals(1, importInto(store, KEY, new Export(SOURCE, List.of(quoted)),
                review(new ReviewedRow(quoted, DECLARED_VISIBLE))));
        assertEquals(List.of(Message.assistant("Infinity")), store.load(KEY).transcript().entries());
    }

    @Test
    void onlyCompleteOrderedToolGroupsSurviveWithOriginalArguments() {
        for (var invalid : List.of(List.of(CALL, FIRST), List.of(SECOND), List.of(CALL, SECOND, FIRST),
                List.of(CALL, FIRST, VISIBLE, SECOND), List.of(CALL, FIRST, FIRST),
                List.of(CALL.replace("\"id\":\"b\"", "\"id\":\"a\""), FIRST, FIRST),
                List.of(CALL.replace("\"a\"", "\"a\",\"id\":\"a\""), FIRST, SECOND),
                List.of(CALL.replace("\"weather\"", "\"weather\",\"extra\":1"), FIRST, SECOND),
                List.of(CALL.replace("\"weather\"", "\"weather\",\"extra\":\"ignored\""), FIRST, SECOND))) {
            reject(KEY, new Export(SOURCE, invalid), new Review(SOURCE, KEY,
                    invalid.stream().map(raw -> new ReviewedRow(raw, DECLARED_VISIBLE)).toList()));
        }
        var batch = new Export(SOURCE, List.of(LEGACY, CALL, FIRST, SECOND, VISIBLE));
        var approval = review(CHECKED, new ReviewedRow(CALL, DECLARED_VISIBLE),
                new ReviewedRow(FIRST, DECLARED_VISIBLE), new ReviewedRow(SECOND, DECLARED_VISIBLE), ANSWER);
        assertEquals(1, importInto(store, KEY, batch, approval));
        var transcript = store.load(KEY).transcript();
        assertEquals(List.of(Message.user("旧消息"),
                Message.assistant("", List.of(new ToolCall("a", "weather", "{ \"city\": \"杭州\" }"),
                        new ToolCall("b", "time", "{}"))),
                Message.toolResult("a", "晴"), Message.toolResult("b", "下午"), Message.assistant("已收到")),
                transcript.entries());
        assertEquals(transcript, TranscriptCodec.decode(TranscriptCodec.encode(transcript)));
    }

    @Test
    void concurrentImportsAndClearedTargetsNeverOverwriteOrDuplicateHistory() throws Exception {
        var batch = new Export(SOURCE, List.of(LEGACY));
        var approval = review(CHECKED);
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var imports = new ArrayList<java.util.concurrent.Future<Boolean>>();
            for (int i = 0; i < 8; i++) {
                imports.add(executor.submit(() -> {
                    try {
                        return importInto(store, KEY, batch, approval) == 1;
                    } catch (SessionConflictException stale) {
                        return false;
                    }
                }));
            }
            int committed = 0;
            for (var result : imports) {
                if (result.get()) committed++;
            }
            assertEquals(1, committed);
        }
        assertEquals(List.of(Message.user("旧消息")), store.load(KEY).transcript().entries());
        assertEquals(2, store.clear(KEY, 1));
        assertThrows(SessionConflictException.class, () -> importInto(store, KEY, batch, approval));
        assertEquals(2, store.load(KEY).version());
        assertTrue(store.load(KEY).transcript().entries().isEmpty());
    }

    @Test
    void uncertainCommitOrUnexpectedVersionNeverTriggersASecondAppend() {
        for (boolean lost : List.of(false, true)) {
            var target = new InMemorySessionStore();
            var uncertain = new SessionStore() {
                int attempts;

                @Override
                public Session load(SessionKey key) {
                    return target.load(key);
                }

                @Override
                public long append(SessionKey key, long expectedVersion, List<Message> entries) {
                    attempts++;
                    target.append(key, expectedVersion, entries);
                    if (lost) throw new IllegalStateException("receipt lost");
                    return 2;
                }
            };
            assertThrows(IllegalStateException.class, () ->
                    importInto(uncertain, KEY, new Export(SOURCE, List.of(LEGACY)), review(CHECKED)));
            assertEquals(1, uncertain.attempts);
            assertEquals(1, target.load(KEY).version());
        }
    }

    @Test
    void diagnosticStringsDoNotExposeMessagesSourceOrOwner() {
        for (var item : List.of(new Export(SOURCE, List.of(LEGACY)), review(CHECKED), CHECKED)) {
            assertFalse(item.toString().contains("旧消息"));
            assertFalse(item.toString().contains(SOURCE));
            assertFalse(item.toString().contains("alice"));
        }
    }

    private static Review review(ReviewedRow... rows) {
        return new Review(SOURCE, KEY, List.of(rows));
    }

    private void reject(SessionKey destination, Export batch, Review approval) {
        var error = assertThrows(IllegalArgumentException.class, () -> importInto(store, destination, batch, approval));
        assertEquals("Legacy export rejected", error.getMessage());
        assertNull(error.getCause());
        assertEquals(Session.empty(destination), store.load(destination));
        assertEquals(Session.empty(KEY), store.load(KEY));
    }
}
