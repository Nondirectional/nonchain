package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.ModelDelta;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class AgentOutputChannelsTest {
    @Test
    void schedulingAndOutputListenersAreIndependent() {
        try (var runtime = AgentRuntime.builder().build()) {
            for (boolean async : List.of(false, true)) {
                for (boolean text : List.of(false, true)) {
                    for (boolean thinking : List.of(false, true)) {
                        check(runtime, async, text, thinking);
                    }
                }
            }
        }
    }

    private static void check(AgentRuntime runtime, boolean async, boolean text, boolean thinking) {
        var model = ScriptedChatModel.builder().reply(ModelResponse.text("private-answer"), List.of(
                new ModelDelta.Thinking("private-thought"), new ModelDelta.Text("private-answer"))).build();
        var spec = AgentSpec.builder().name("office").model(model).build();
        var events = new ArrayList<RunEvent>();
        var answer = new StringBuilder();
        var thoughts = new StringBuilder();
        var request = RunRequest.builder().identity(new RunIdentity("org", "alice"))
                .sessionId("home").input("private-question");
        if (text) request.onText(answer::append);
        if (thinking) request.onThinking(thoughts::append);

        RunResult result = async
                ? runtime.start(spec, request.build(), events::add).await()
                : runtime.run(spec, request.onEvent(events::add).build());

        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals("private-answer", result.output());
        assertEquals(text || thinking, model.calls().getFirst().streaming());
        assertEquals(text ? "private-answer" : "", answer.toString());
        assertEquals(thinking ? "private-thought" : "", thoughts.toString());
        assertInstanceOf(RunEvent.Started.class, events.getFirst());
        assertInstanceOf(RunEvent.Terminal.class, events.getLast());
        assertFalse(events.toString().contains("private-"));
        model.assertExhausted();
    }
}
