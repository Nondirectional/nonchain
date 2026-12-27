package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.TokenUsage;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ChildRunPrivacyTest {
    @Test
    void childDataIsPrivateBeforeAnyCallbackAndOnlyAuthorizedResultsReachTheParent() {
        for (boolean withProvider : List.of(false, true)) {
            var model = ScriptedChatModel.of(delegate(false).withUsage(new TokenUsage(10, 1)),
                    new ModelResponse("parent-secret", "parent-thought", List.of(), StopReason.STOP,
                            Optional.of(new TokenUsage(12, 2))));
            var kid = ScriptedChatModel.of(call("private-id", "private-operation").withUsage(new TokenUsage(7, 3)),
                    new ModelResponse("child-secret", "child-thought", List.of(), StopReason.STOP,
                            Optional.of(new TokenUsage(9, 1))));
            var tool = Tool.define("private-operation", "secret description", Empty.class, String.class,
                    (ctx, args) -> { throw new IllegalArgumentException("secret diagnostics"); });
            var spec = parent(model).delegates(child(kid).tools(tool).build()).build();
            var traces = new InMemoryTraceStore(8);
            var callbacks = new AtomicInteger();
            var progress = new ArrayList<Object>();
            var output = new StringBuilder();
            var thoughts = new StringBuilder();
            var input = request().input("secret input").allowContentRecording(true).onText(output::append)
                    .onThinking(thoughts::append).onEvent(progress::add).onChildProgress(progress::add).build();
            var builder = AgentRuntime.builder().authorization(a -> true)
                    .diagnostics((id, ex) -> callbacks.incrementAndGet())
                    .telemetry(Telemetry.recording(traces, (owner, field, raw) -> {
                        callbacks.incrementAndGet();
                        return raw;
                    }));
            if (withProvider) {
                builder.contextProvider(ctx -> ContextSnapshot.of("secret platform", List.of("secret reference")));
            }
            try (var runtime = builder.build()) {
                var result = runtime.run(spec, input);
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals("parent-secret", result.output());
                assertEquals("parent-secret", output.toString());
                assertEquals("parent-thought", thoughts.toString());
                assertEquals(new TokenUsage(38, 7), result.usage().orElseThrow());
                var child = result.children().getFirst();
                assertEquals(new TokenUsage(16, 4), child.usage().orElseThrow());
                assertEquals(8192, child.contextWindow().orElseThrow());
                assertEquals(Message.toolResult("private-id", "TOOL_FAILED"),
                        kid.calls().getLast().request().messages().getLast());
                assertEquals(Message.toolResult("delegate", "child-secret"),
                        model.calls().getLast().request().messages().getLast());
                var outer = traces.find(new SessionKey(OWNER, "office", "home"), result.runId()).orElseThrow();
                var inner = traces.find(new SessionKey(OWNER, "writer", "home"), child.link().runId()).orElseThrow();
                var publicView = progress.toString() + TraceCodec.encode(inner) + TraceCodec.encode(outer) + result;
                for (var marker : List.of("secret", "thought", "private-", "draft", "delegate_to_subagent")) {
                    assertFalse(publicView.contains(marker), marker);
                }
                assertEquals(0, callbacks.get());
                assertEquals(result.usage(), outer.usage());
                assertEquals(child.usage(), inner.usage());
                assertEquals(child.contextWindow(), inner.contextWindow());
            }
            assertTrue(model.calls().stream().allMatch(c -> c.streaming() && c.request().privateContext()));
            assertTrue(kid.calls().stream().allMatch(c -> c.streaming() && c.request().privateContext()));
            model.assertExhausted();
            kid.assertExhausted();
        }
    }
}
