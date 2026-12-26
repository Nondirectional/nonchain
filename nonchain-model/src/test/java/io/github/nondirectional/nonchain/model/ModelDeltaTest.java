package io.github.nondirectional.nonchain.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class ModelDeltaTest {
    @Test
    void separatesVisibleTextAndThinkingWithoutLosingSpaces() {
        assertEquals(List.of(new ModelDelta.Text(" ")), ModelDelta.split(" ", null, null, null));
        assertEquals(List.of(new ModelDelta.Thinking("t")), ModelDelta.split(null, "t", null, null));
        assertEquals(List.of(new ModelDelta.Text("x"), new ModelDelta.Thinking("t")),
                ModelDelta.split("x", "t", null, null));
    }

    @Test
    void keepsMultipleCallsAndFinishInOrder() {
        var first = new ModelDelta.ToolFragment(0, "a", "search", null);
        var second = new ModelDelta.ToolFragment(1, "b", "translate", null);
        var tools = new ArrayList<>(List.of(first, second));
        var deltas = ModelDelta.split("start", "thinking", tools, StopReason.TOOL_CALLS);
        tools.clear();
        assertEquals(List.of(new ModelDelta.Text("start"), new ModelDelta.Thinking("thinking"),
                first, second, new ModelDelta.Finished(StopReason.TOOL_CALLS)), deltas);
        var a = assertInstanceOf(ModelDelta.ToolFragment.class, deltas.get(2));
        var b = assertInstanceOf(ModelDelta.ToolFragment.class, deltas.get(3));
        assertEquals(0, a.index());
        assertEquals("a", a.id());
        assertEquals("search", a.name());
        assertEquals(1, b.index());
        assertEquals("b", b.id());
        assertEquals("translate", b.name());
        assertEquals(StopReason.TOOL_CALLS, assertInstanceOf(ModelDelta.Finished.class, deltas.getLast()).reason());
        assertThrows(UnsupportedOperationException.class, deltas::clear);
    }

    @Test
    void fragmentsPreservePartialArgumentsWithoutInventingNamesOrIds() {
        var first = new ModelDelta.ToolFragment(0, "a", "search", "{\"qu");
        var next = new ModelDelta.ToolFragment(0, null, null, "ery\":");
        assertEquals(List.of(first), ModelDelta.split(null, null, List.of(first), null));
        assertNull(next.id());
        assertNull(next.name());
        assertEquals(0, next.index());
        assertEquals("{\"qu", first.argumentsDelta());
        assertEquals("ery\":", next.argumentsDelta());
        assertEquals("{\"query\":", first.argumentsDelta() + next.argumentsDelta());
        assertEquals(first.index(), next.index());
        assertThrows(IllegalArgumentException.class, () -> new ModelDelta.ToolFragment(-1, null, null, null));
    }

    @Test
    void emptyChunksAndMissingToolListsNeedNoNullChecks() {
        assertEquals(List.of(), ModelDelta.split(null, null, null, null));
        assertEquals(List.of(), ModelDelta.split("", "", List.of(), null));
        assertEquals(List.of(new ModelDelta.Finished(StopReason.STOP)),
                ModelDelta.split(null, null, null, StopReason.STOP));
    }

    @Test
    void unknownUsageAndZeroUsageAreDifferent() {
        var response = ModelResponse.text("answer");
        var zero = response.withUsage(new TokenUsage(0, 0));
        assertTrue(response.usage().isEmpty());
        assertEquals(0, zero.usage().orElseThrow().totalTokens());
        assertEquals(24, new TokenUsage(9, 3).plus(new TokenUsage(9, 3)).totalTokens());
        assertThrows(IllegalArgumentException.class, () -> new TokenUsage(-1, 0));
        assertThrows(ArithmeticException.class, () -> new TokenUsage(Long.MAX_VALUE, 1));
    }

    @Test
    void onlyCompleteToolResponsesCanBecomeCalls() {
        var call = new ToolCall("a", "search", "secret");
        var calls = new ArrayList<>(List.of(call));
        var response = ModelResponse.tools(calls);
        calls.clear();
        assertEquals(List.of(call), response.asMessage().toolCalls());
        assertThrows(UnsupportedOperationException.class, () -> response.toolCalls().clear());
        assertThrows(IllegalArgumentException.class, () -> ModelResponse.tools(List.of()));
        assertThrows(IllegalArgumentException.class, () -> new ModelResponse("", "", List.of(call),
                StopReason.LENGTH, Optional.empty()));
        assertFalse(response.toString().contains("secret"));
        assertFalse(call.toString().contains("secret"));
    }
}
