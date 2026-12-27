package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ToolCall;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.stream.IntStream;

import static io.github.nondirectional.nonchain.agent.ContextWindow.*;
import static org.junit.jupiter.api.Assertions.*;

class ContextWindowTest {
    private static final Message SYSTEM = Message.system("你是一个助手");
    private static final Message CALL = Message.assistant("", List.of(new ToolCall("a", "weather", "{}")));
    private static final Message RESULT = Message.toolResult("a", "晴天，25度");
    private static final Message QUESTION = Message.user("上海呢？");
    private static final Message ANSWER = Message.assistant("上海多云");

    @Test
    void slidingWindowLeavesTheSourceIntact() {
        var history = IntStream.rangeClosed(1, 6).mapToObj(i -> Message.user("问题" + i)).toList();
        var source = new ArrayList<>(history);
        var view = lastMessages(source, 4);
        assertEquals(history.subList(2, 6), view);
        assertEquals(history, source);
        source.clear();
        assertEquals(Message.user("问题3"), view.getFirst());
        assertEquals(Message.user("问题6"), view.getLast());
        assertThrows(UnsupportedOperationException.class, view::clear);
    }

    @Test
    void messageAndTokenLimitsReserveEverySystemInstructionInSourceOrder() {
        var second = Message.system("保留");
        var history = List.of(SYSTEM, Message.user("old"), Message.assistant("old answer"), QUESTION, second, ANSWER);
        var expected = List.of(SYSTEM, QUESTION, second, ANSWER);
        assertEquals(expected, lastMessages(history, 4));
        assertEquals(expected, lastTokens(history, 16, m -> m.text().length()));
        assertEquals(List.of(SYSTEM, QUESTION, ANSWER), lastMessages(
                List.of(SYSTEM, Message.user("old"), Message.assistant("old"), QUESTION, ANSWER), 3));
        assertThrows(IllegalArgumentException.class, () -> lastMessages(history, 1));
        assertThrows(IllegalArgumentException.class, () -> lastTokens(history, 5, m -> m.text().length()));
    }

    @Test
    void bothWindowsRetainOrRemoveTheWholeGroupAtItsBoundary() {
        var history = List.of(Message.user("北京天气怎么样？"), CALL, RESULT, Message.assistant("北京晴天"), QUESTION);
        assertEquals(history.subList(1, 5), lastMessages(history, 4));
        assertEquals(history.subList(3, 5), lastMessages(history, 3));
        assertEquals(history.subList(1, 5), lastTokens(history, 100, m -> 25));
        assertEquals(history.subList(3, 5), lastTokens(history, 99, m -> 25));
        var group = Message.assistant("", List.of(new ToolCall("a", "one", "{}"), new ToolCall("b", "two", "{}")));
        var multi = List.of(CALL, RESULT, group, RESULT, Message.toolResult("b", "ok"), QUESTION);
        for (int size = 1; size <= 6; size++) {
            var selected = lastMessages(multi, size);
            assertEquals(size < 4 ? List.of(QUESTION) : size == 6 ? multi : multi.subList(2, 6), selected);
            assertEquals(selected, lastTokens(multi, size * 5L, m -> 5));
            assertEquals(selected, new Transcript(selected).entries());
        }
    }

    @Test
    void bothWindowsDropReversedIncompleteAndOrphanedGroupsWithoutRepairingTheSource() {
        var multi = Message.assistant("", List.of(new ToolCall("a", "one", "{}"), new ToolCall("b", "two", "{}")));
        var b = Message.toolResult("b", "b");
        for (var invalid : List.of(List.of(RESULT, CALL), List.of(RESULT), List.of(multi, RESULT),
                List.of(multi, b, RESULT), List.of(CALL, b))) {
            var raw = new ArrayList<>(invalid);
            raw.addAll(List.of(QUESTION, ANSWER, Message.user("广州呢？")));
            var before = List.copyOf(raw);
            assertEquals(before.subList(invalid.size(), before.size()), lastMessages(raw, 3));
            assertEquals(List.of(ANSWER, Message.user("广州呢？")), lastTokens(raw, 30, m -> 15));
            assertEquals(before.subList(invalid.size(), before.size()), lastTokens(raw, 100, m -> 1));
            assertEquals(before, raw);
            assertThrows(IllegalArgumentException.class, () -> new Transcript(raw));
        }
    }

    @Test
    void tokenPruningRetainsTheLatestInputAndNeverTrimsWithinLimit() {
        var history = IntStream.rangeClosed(1, 10)
                .mapToObj(i -> Message.user("这是第" + i + "条消息用于测试token限制裁剪功能")).toList();
        var view = lastTokens(history, 30, m -> m.text().length());
        assertEquals(List.of(history.getLast()), view);
        assertTrue(view.getLast().text().contains("第10条"));
        assertTrue(view.stream().mapToInt(m -> m.text().length()).sum() <= 30);
        assertEquals(history, lastTokens(history, 10000, m -> m.text().length()));
        assertEquals(history, lastTokens(history, 1, ignored -> 0));
    }

    @Test
    void invalidOrOverflowingCostsNeverBuyAnotherMessage() {
        var history = List.of(CALL, RESULT, QUESTION);
        assertThrows(IllegalArgumentException.class, () -> lastTokens(history, 1, m -> -1));
        assertThrows(IllegalArgumentException.class, () -> lastTokens(history, 0, m -> 1));
        assertThrows(IllegalArgumentException.class, () -> lastMessages(history, -1));
        assertEquals(List.of(QUESTION), lastTokens(history, Long.MAX_VALUE, ignored -> Long.MAX_VALUE));
        assertEquals(List.of(), lastTokens(history, 1, ignored -> Long.MAX_VALUE));
    }
}
