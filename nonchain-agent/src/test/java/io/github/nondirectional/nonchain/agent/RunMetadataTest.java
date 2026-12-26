package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import static io.github.nondirectional.nonchain.agent.TraceFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class RunMetadataTest {
    @Test
    void metadataRemainsIdenticalWithEitherTransportAndWithTracingOnOrOff() {
        for (boolean known : List.of(true, false)) {
            for (boolean streaming : List.of(true, false)) {
                for (boolean tracing : List.of(true, false)) {
                    for (boolean finish : List.of(true, false)) {
                        var caps = known ? ModelCapabilities.of(8192, 1024, ModelCapabilities.Feature.values())
                                : ModelCapabilities.unknown(ModelCapabilities.Feature.values());
                        var model = ScriptedChatModel.builder().config(new ModelConfig("fixture", caps))
                                .reply(MORE).reply(finish ? DONE : MORE).build();
                        var store = new InMemoryTraceStore(1);
                        var events = new ArrayList<RunEvent>();
                        var request = input().onEvent(events::add);
                        var text = new StringBuilder();
                        if (streaming) {
                            request.onText(text::append);
                        }
                        var run = run(model, request.build(), tracing ? Telemetry.metadata(store) : Telemetry.off());
                        var result = execute(run, success());
                        assertEquals(finish ? RunStatus.COMPLETED : RunStatus.STEP_LIMIT_REACHED, result.status());
                        assertEquals(known ? OptionalLong.of(8192) : OptionalLong.empty(), result.contextWindow());
                        assertEquals(finish ? DONE.text() : "", result.output());
                        assertEquals(streaming && finish ? DONE.text() : "", text.toString());
                        assertEquals(Optional.of(finish ? new TokenUsage(17, 7) : new TokenUsage(16, 8)), result.usage());
                        assertEquals(24, result.usage().orElseThrow().totalTokens());
                        assertTrue(result.steps().stream().allMatch(s ->
                                s.response().usage().orElseThrow().totalTokens() == 12));
                        assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
                        assertEquals(new RunEvent.Terminal(run.id, result.status(), 2), events.getLast());
                        assertEquals(tracing ? 1 : 0, store.size());
                        if (tracing) {
                            var trace = store.find(run.session.key(), result.runId()).orElseThrow();
                            assertEquals(result.status(), trace.status());
                            assertEquals(result.usage(), trace.usage());
                            assertEquals(result.contextWindow(), trace.contextWindow());
                            assertEquals(2, trace.completedSteps());
                        }
                        model.assertExhausted();
                    }
                }
            }
        }
    }
}
