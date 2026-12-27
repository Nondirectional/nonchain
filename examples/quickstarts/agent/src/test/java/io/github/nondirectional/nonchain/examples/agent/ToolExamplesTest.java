package io.github.nondirectional.nonchain.examples.agent;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ToolSchema;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Map;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ToolExamplesTest {
    @Test
    void onlyCityIsVisibleAndAWeatherAnswerTakesTwoSteps() {
        var demo = WeatherLoop.run(false);
        var result = demo.result();
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals("杭州现在 22 ℃", result.output());
        assertEquals(2, result.steps().size());
        assertEquals(1, demo.reads());
        var schema = demo.requests().getFirst().tools().getFirst();
        assertEquals("weather", schema.name());
        assertEquals(Set.of("city"), ((Map<?, ?>) schema.parameters().definition().get("properties")).keySet());
        assertEquals("{\"city\":\"杭州\"}", result.steps().getFirst().response().toolCalls().getFirst().arguments());
        assertEquals(Message.toolResult("w1", "{\"city\":\"杭州\",\"temperature\":22.0}"),
                demo.requests().getLast().messages().getLast());
    }

    @Test
    void partialOutputIsNotSuccessAfterTheLastGraceTurn() {
        var demo = WeatherLoop.run(true);
        assertEquals(RunStatus.STEP_LIMIT_REACHED, demo.result().status());
        assertEquals("正在查询", demo.result().output());
        assertEquals(4, demo.result().steps().size());
        assertEquals(4, demo.reads());
    }

    @Test
    void parallelToolsReturnInRequestOrderBeforeTheSkillIsInjected() {
        var demo = ParallelBrief.run(true);
        assertEquals(RunStatus.COMPLETED, demo.result().status());
        assertTrue(demo.result().output().startsWith("建议"));
        assertEquals(1, demo.weatherReads());
        assertEquals(1, demo.trafficReads());
        assertEquals(List.of(2, 1), demo.completionOrder());
        assertEquals(0, demo.sent());
        assertEquals(1, demo.skillReads());
        assertEquals(2, demo.requests().size());
        var first = demo.requests().getFirst();
        assertEquals(List.of("weather", "traffic", "brief"), first.tools().stream().map(ToolSchema::name).toList());
        assertFalse(first.messages().contains(Message.system(ParallelBrief.INSTRUCTIONS)));
        var actions = demo.result().steps().getFirst().toolResults();
        assertEquals(List.of("a", "b", "c", "d"), actions.stream().map(ToolAction::callId).toList());
        assertEquals(new ToolResult.Denied(ToolResult.DenialCode.TOOL_NOT_AVAILABLE), actions.get(2).result());
        var messages = demo.requests().getLast().messages();
        assertEquals(List.of(
                Message.toolResult("a", "{\"city\":\"杭州\",\"temperature\":22.0}"),
                Message.toolResult("b", "路况畅通"),
                Message.toolResult("c", "TOOL_NOT_AVAILABLE"),
                Message.toolResult("d", "Skill brief 已加载"),
                Message.system(ParallelBrief.INSTRUCTIONS)), messages.subList(messages.size() - 5, messages.size()));
    }

    @Test
    void aHiddenSkillDoesNotReadOrInjectItsBody() {
        var demo = ParallelBrief.run(false);
        assertEquals(RunStatus.COMPLETED, demo.result().status());
        assertEquals(0, demo.sent());
        assertEquals(0, demo.skillReads());
        assertEquals(new ToolResult.Denied(ToolResult.DenialCode.TOOL_NOT_AVAILABLE),
                demo.result().steps().getFirst().toolResults().getLast().result());
        for (var request : demo.requests()) {
            assertEquals(List.of("weather", "traffic"), request.tools().stream().map(ToolSchema::name).toList());
            assertTrue(request.messages().stream().noneMatch(m -> m.text().contains(ParallelBrief.INSTRUCTIONS)));
        }
    }
}
