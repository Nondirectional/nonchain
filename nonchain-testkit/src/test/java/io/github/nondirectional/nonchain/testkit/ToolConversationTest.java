package io.github.nondirectional.nonchain.testkit;

import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ToolConversationTest {
    private static final ToolSchema WEATHER = new ToolSchema("weather", "lookup",
            new JsonSchema(Map.of("type", "object")));
    private static final ToolCall CALL = new ToolCall("call-1", "weather", "{\"city\":\"杭州\"}");

    @Test
    void replaysAnEntireConversationInEitherMode() {
        for (boolean streaming : List.of(false, true)) {
            var weather = new FakeTool(WEATHER, call -> {
                assertEquals("{\"city\":\"杭州\"}", call.arguments());
                return "22 ℃";
            });
            var model = ScriptedChatModel.builder()
                    .reply(ModelResponse.tools(List.of(CALL)).withUsage(new TokenUsage(8, 3)))
                    .respond(call -> {
                        assertEquals(2, call.number());
                        assertEquals(streaming, call.streaming());
                        assertEquals(List.of(WEATHER), call.request().tools());
                        assertEquals(List.of(Message.user("天气？"), Message.assistant("", List.of(CALL)),
                                Message.toolResult("call-1", "22 ℃")), call.request().messages());
                        return ModelResponse.text("杭州 22 ℃").withUsage(new TokenUsage(15, 4));
                    }).build();

            var events = new EventRecorder<ModelDelta>();
            var input = ModelRequest.user("天气？").toBuilder().tools(List.of(weather.schema())).build();
            var first = streaming ? model.stream(input, events) : model.generate(input);
            var result = weather.execute(first.toolCalls().getFirst());
            var followUp = input.toBuilder().messages(List.of(
                    input.messages().getFirst(), first.asMessage(), result)).build();
            var last = streaming ? model.stream(followUp, events) : model.generate(followUp);

            assertEquals("杭州 22 ℃", last.requireText());
            assertEquals(30, first.usage().orElseThrow().plus(last.usage().orElseThrow()).totalTokens());
            model.assertExhausted();
            weather.assertCallCount(1);
            assertEquals(List.of(CALL), weather.calls());
            events.assertSequence(streaming ? List.of(
                    new ModelDelta.ToolFragment(0, "call-1", "weather", "{\"city\":\"杭州\"}"),
                    new ModelDelta.Finished(StopReason.TOOL_CALLS),
                    new ModelDelta.Text("杭州 22 ℃"),
                    new ModelDelta.Finished(StopReason.STOP)) : List.of());
        }
    }

    @Test
    void toolNameMismatchNeverCallsHandlerAndMatchingFailureIsCounted() {
        var executions = new AtomicInteger();
        var tool = new FakeTool(WEATHER, call -> {
            executions.incrementAndGet();
            throw new IllegalArgumentException("fixture");
        });
        var before = tool.calls();
        var mismatch = new ToolCall("wrong", "secret", "private");
        var e = assertThrows(AssertionError.class, () -> tool.execute(mismatch));
        assertFalse(e.getMessage().contains("secret"));
        assertFalse(e.getMessage().contains("private"));
        assertEquals(0, executions.get());
        tool.assertCallCount(0);
        assertThrows(IllegalArgumentException.class, () -> tool.execute(CALL));
        tool.assertCallCount(1);
        assertEquals(1, executions.get());
        assertTrue(before.isEmpty());
        assertThrows(UnsupportedOperationException.class, () -> tool.calls().clear());
    }

    @Test
    void snapshotsAndAssertionMessagesDoNotChangeOrDiscloseContent() {
        var recorder = new EventRecorder<String>();
        recorder.accept("secret");
        var snapshot = recorder.snapshot();
        recorder.accept("private");
        assertEquals(List.of("secret"), snapshot);
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        recorder.assertCount(2);
        assertThrows(AssertionError.class, () -> recorder.assertCount(3));
        var failure = assertThrows(AssertionError.class,
                () -> recorder.assertSequence(List.of("secret", "hidden")));
        assertEquals("Unexpected event at index 1", failure.getMessage());
    }
}
