package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ToolResultTest {
    private record Empty() {}

    @Test
    void executionErrorIsSafeAndTheModelCanContinueAfterOneFailure() {
        for (boolean streaming : List.of(false, true)) {
            var calls = new AtomicInteger();
            var broken = Tool.define("broken", "broken", Empty.class, String.class, (c, input) -> {
                calls.incrementAndGet();
                throw new IllegalStateException("private-connection-info");
            });
            var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("a", "broken", "{}"))),
                    ModelResponse.text("alternative"));
            var events = new ArrayList<RunEvent>();
            var agent = AgentSpec.builder().name("bot").model(model).tools(broken).build();
            var request = RunRequest.builder().identity(new RunIdentity("org", "alice")).sessionId("s")
                    .input("go").onEvent(events::add);
            if (streaming) {
                request.onText(ignored -> {});
            }
            try (var runtime = AgentRuntime.builder().authorization(access -> true).build()) {
                var result = runtime.run(agent, request.build());
                model.assertExhausted();
                assertTrue(model.calls().stream().allMatch(c -> c.streaming() == streaming));
                assertEquals(1, calls.get());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals("alternative", result.output());
                assertEquals(List.of(new ToolAction("a", new ToolResult.Failed())),
                        result.steps().getFirst().toolResults());
                assertEquals(Message.toolResult("a", "TOOL_FAILED"), model.calls().getLast().request().messages().getLast());
                assertEquals(List.of(new RunEvent.ToolStarted(result.runId(), 1, 1)),
                        events.stream().filter(RunEvent.ToolStarted.class::isInstance).toList());
                assertEquals(List.of(new RunEvent.ToolFinished(result.runId(), 1, 1, RunEvent.ToolOutcome.FAILED)),
                        events.stream().filter(RunEvent.ToolFinished.class::isInstance).toList());
                assertFalse(events.toString().contains("private-connection-info"));
            }
        }
    }

    @Test
    void onlyTheMessageProjectionOfBusinessTextAndADenialCanCoincide() {
        for (var code : ToolResult.DenialCode.values()) {
            var business = new ToolAction("match", new ToolResult.Success(code.name()));
            var denied = new ToolAction("match", new ToolResult.Denied(code));
            assertEquals(business.asMessage(), denied.asMessage());
            assertNotEquals(business, denied);
            assertInstanceOf(ToolResult.Success.class, business.result());
            assertInstanceOf(ToolResult.Denied.class, denied.result());
        }
    }
}
