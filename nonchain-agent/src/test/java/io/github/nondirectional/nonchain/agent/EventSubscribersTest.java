package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class EventSubscribersTest {
    @Test
    void eachRecipientGetsTheSameOrderedProgressAndNoLiveOutput() {
        for (boolean throwing : List.of(false, true)) {
            var first = new ArrayList<RunEvent>();
            var second = new ArrayList<RunEvent>();
            var model = ScriptedChatModel.of(ModelResponse.text("private-text"));
            var spec = AgentSpec.builder().name("private-agent").model(model).build();
            var text = new StringBuilder();
            var input = RunRequest.builder().identity(new RunIdentity("tenant", "user")).sessionId("home")
                    .input("private-question").onText(text::append).onEvent(e -> {
                        first.add(e);
                        if (throwing) {
                            throw new IllegalStateException("private-error");
                        }
                    }).build();
            var handle = AgentRuntime.builder().build().start(spec, input, second::add);
            var result = handle.await();
            var replay = new ArrayList<RunEvent>();
            handle.subscribe(replay::add);
            assertEquals("private-text", text.toString());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(first, second);
            assertEquals(second, replay);
            assertEquals(1, replay.stream().filter(RunEvent.Terminal.class::isInstance).count());
            assertFalse(replay.toString().contains("private-"));
        }
    }
}
