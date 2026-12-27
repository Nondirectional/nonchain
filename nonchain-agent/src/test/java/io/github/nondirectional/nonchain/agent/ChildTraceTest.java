package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.TraceSpan.Kind.*;
import static org.junit.jupiter.api.Assertions.*;

class ChildTraceTest {
    @Test
    void logicalTreeLinksBothDirectionsAcrossStoresWithoutSharingSubscriptionsOrSpanScope() {
        for (boolean tracing : List.of(true, false)) {
            for (boolean background : List.of(false, true)) {
                var contexts = new CopyOnWriteArrayList<TraceContext>();
                var events = new CopyOnWriteArrayList<RunEvent>();
                var model = ScriptedChatModel.of(delegate(background), ModelResponse.text("provisional"),
                        ModelResponse.text("final"));
                var kid = ScriptedChatModel.of(call("id", "private-tool"), ModelResponse.text("private value"));
                var tool = Tool.define("private-tool", "internal", Empty.class, String.class, (scope, args) -> {
                    TraceContext.current().ifPresent(contexts::add);
                    return "private body";
                });
                var traces = new InMemoryTraceStore(10);
                var spec = parent(model).delegates(child(kid).tools(tool).build()).build();
                var input = request().onEvent(events::add).build();
                try (var runtime = AgentRuntime.builder().authorization(a -> true)
                        .telemetry(tracing ? Telemetry.metadata(traces) : Telemetry.off()).build()) {
                    var result = runtime.run(spec, input);
                    assertTrue(TraceContext.current().isEmpty());
                    var link = result.children().getFirst().link();
                    var parentKey = SessionKey.of(spec, input);
                    var childKey = new SessionKey(OWNER, "writer", "home");
                    assertTrue(events.stream().allMatch(e -> e.runId().equals(result.runId())));
                    assertEquals(List.of(new RunEvent.ToolStarted(result.runId(), 1, 1)),
                            events.stream().filter(RunEvent.ToolStarted.class::isInstance).toList());
                    assertEquals(background, link.background());
                    assertEquals(result.runId(), link.parentRunId());
                    assertNotEquals(link.runId(), result.runId());
                    assertTrue(traces.find(parentKey, link.runId()).isEmpty());
                    assertTrue(traces.find(childKey, result.runId()).isEmpty());
                    assertTrue(traces.find(new SessionKey(new RunIdentity("else", "operator"), "writer", "home"),
                            link.runId()).isEmpty());
                    if (tracing) {
                        var parentTrace = traces.find(parentKey, result.runId()).orElseThrow();
                        var childTrace = traces.find(childKey, link.runId()).orElseThrow();
                        var encoded = TraceCodec.encode(parentTrace) + TraceCodec.encode(childTrace);
                        assertFalse((encoded + events).contains("private"));
                        assertEquals(parentTrace, TraceCodec.decode(TraceCodec.encode(parentTrace)));
                        assertEquals(childTrace, TraceCodec.decode(TraceCodec.encode(childTrace)));
                        var action = span(parentTrace, TOOL);
                        assertEquals(link.step(), action.step());
                        assertEquals(link.position(), action.position());
                        assertEquals(link.runId().toString(), action.attributes().get("childRunId"));
                        assertEquals(background, action.attributes().get("background"));
                        var root = span(childTrace, RUN);
                        assertEquals(result.runId().toString(), root.attributes().get("parentRunId"));
                        assertEquals(link.step(), ((Number) root.attributes().get("parentStep")).intValue());
                        assertEquals(link.position(), ((Number) root.attributes().get("parentPosition")).intValue());
                        assertEquals(background, root.attributes().get("background"));
                        var childTool = span(childTrace, TOOL);
                        assertEquals(root.id(), span(childTrace, MODEL).parentId());
                        assertEquals(span(childTrace, MODEL).id(), childTool.parentId());
                        assertEquals(List.of(new TraceContext(link.runId(), childTool.id())), contexts);
                    } else {
                        assertTrue(contexts.isEmpty());
                        assertTrue(traces.find(parentKey, result.runId()).isEmpty());
                        assertTrue(traces.find(childKey, link.runId()).isEmpty());
                    }
                }
            }
        }
    }

    private static TraceSpan span(RunTrace trace, TraceSpan.Kind kind) {
        return trace.spans().stream().filter(item -> item.kind() == kind).findFirst().orElseThrow();
    }
}
