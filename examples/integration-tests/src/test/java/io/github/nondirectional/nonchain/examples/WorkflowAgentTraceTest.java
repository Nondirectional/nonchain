package io.github.nondirectional.nonchain.examples;

import com.fasterxml.jackson.databind.ObjectMapper;
import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import io.github.nondirectional.nonchain.workflow.Workflow;
import io.github.nondirectional.nonchain.workflow.WorkflowTrace;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.*;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class WorkflowAgentTraceTest {
    private record State(int left, String message) {}
    private record Empty() {}

    private final RunIdentity identity = new RunIdentity("secret-tenant", "secret-user");
    private final SessionKey parent = new SessionKey(identity, "office", "secret-home");
    private final SessionKey child = new SessionKey(identity, "writer", "secret-home");
    private final TraceStore store = new InMemoryTraceStore(32);
    private final Map<RunId, WorkflowTrace<State>> workflows = new ConcurrentHashMap<>();
    private final Map<WorkflowTrace.Context, RunResult> calls = new ConcurrentHashMap<>();
    private final Set<TraceContext> leaves = ConcurrentHashMap.newKeySet();

    @Test
    void nodeBodyAgentInheritsNodeSpanAsParent() throws Exception {
        var flow = flow(true);
        try (var workers = Executors.newVirtualThreadPerTaskExecutor()) {
            var one = workers.submit(() -> flow.run(new State(2, "secret-a")));
            var two = workers.submit(() -> flow.run(new State(2, "secret-b")));
            for (var future : List.of(one, two)) {
                var result = future.get(5, TimeUnit.SECONDS);
                assertEquals(List.of("review", "review"), result.executedNodes());
                var trace = export(result.runId());
                for (int step = 1; step <= 2; step++) {
                    var context = new WorkflowTrace.Context(result.runId(), step);
                    var run = calls.get(context);
                    var root = store.find(parent, run.runId()).orElseThrow().spans().getFirst();
                    var id = ApplicationTrace.agent(run.runId(), root.id());
                    var node = ApplicationTrace.node(context);
                    assertEquals(node, trace.byId(id).parent());
                    assertEquals(result.runId().toString(), trace.byId(node).parent());
                }
            }
        }
        assertEquals(4, calls.size());
        assertEquals(4, leaves.size());
        assertEquals(4, calls.values().stream().map(RunResult::runId).distinct().count());
        assertTrue(WorkflowTrace.current().isEmpty());
        assertTrue(TraceContext.current().isEmpty());
    }

    @Test
    void flowAgentSubAgentToolFullNestingSingleTree() throws Exception {
        var result = flow(true).run(new State(1, "secret-input"));
        var tree = export(result.runId());
        assertEquals(1, tree.spans().stream().filter(s -> s.parent() == null).count());
        assertEquals(1, tree.spans().stream().filter(s -> s.type().equals("graph_run")).count());
        assertEquals(1, tree.spans().stream().filter(s -> s.type().equals("graph_node")).count());
        assertEquals(2, tree.spans().stream().filter(s -> s.type().equals("agent_run")).count());
        var leaf = leaves.iterator().next();
        var parentRun = calls.get(new WorkflowTrace.Context(result.runId(), 1));
        var parentTrace = store.find(parent, parentRun.runId()).orElseThrow();
        var delegation = parentTrace.spans().stream().filter(span -> span.kind() == TraceSpan.Kind.TOOL
                && span.step() == 1 && span.position() == 2).findFirst().orElseThrow();
        var childTrace = store.find(child, leaf.runId()).orElseThrow();
        var childRoot = childTrace.spans().getFirst();
        assertEquals(2 + parentTrace.spans().size() + childTrace.spans().size(), tree.spans().size());
        assertEquals(ApplicationTrace.agent(parentRun.runId(), delegation.id()),
                tree.byId(ApplicationTrace.agent(leaf.runId(), childRoot.id())).parent());
        var path = new ArrayList<String>();
        var current = tree.byId(ApplicationTrace.agent(leaf.runId(), leaf.spanId()));
        while (current != null) {
            assertTrue(path.size() < tree.spans().size(), "cycle");
            path.add(current.type());
            current = current.parent() == null ? null : tree.byId(current.parent());
        }
        assertEquals(List.of("tool", "llm", "agent_run", "tool", "llm", "agent_run", "graph_node", "graph_run"), path);
        assertEquals(tree, roundTrip(tree));
        assertThrows(NoSuchElementException.class,
                () -> ApplicationTrace.join(workflows.get(result.runId()), calls, store, child, parent));
    }

    @Test
    void jsonExportContainsAllSpanTypes() throws Exception {
        var result = flow(true).run(new State(1, "secret-state"));
        var tree = roundTrip(export(result.runId()));
        assertEquals(result.runId().toString(), tree.spans().getFirst().id());
        assertEquals(Set.of("graph_run", "graph_node", "agent_run", "llm", "tool"),
                new HashSet<>(tree.spans().stream().map(ApplicationTrace.Span::type).toList()));
        var seen = new HashSet<String>();
        for (var span : tree.spans()) {
            if (span.parent() != null) assertTrue(seen.contains(span.parent()));
            assertTrue(seen.add(span.id()));
        }
    }

    @Test
    void disabledWorkflowRecordingDoesNotInventAParent() {
        var result = flow(false).run(new State(1, "secret-state"));
        assertEquals(0, result.state().left());
        assertTrue(workflows.isEmpty());
        assertTrue(calls.isEmpty());
        assertEquals(1, leaves.size());
    }

    private static ApplicationTrace roundTrip(ApplicationTrace trace) throws Exception {
        var mapper = new ObjectMapper();
        var json = mapper.writeValueAsString(trace);
        assertFalse(json.contains("secret-"));
        return mapper.readValue(json, ApplicationTrace.class);
    }

    private ApplicationTrace export(RunId id) {
        return ApplicationTrace.join(workflows.get(id), calls, store, parent, child);
    }

    private Workflow<State> flow(boolean record) {
        var builder = Workflow.<State>builder().name("secret-process").startAt("review").maxSteps(2)
                .step("review", state -> {
                    var node = WorkflowTrace.current();
                    assertEquals(record, node.isPresent());
                    var run = invoke(state.message());
                    assertEquals(RunStatus.COMPLETED, run.status());
                    assertEquals("secret-answer", run.output());
                    assertEquals(node, WorkflowTrace.current());
                    assertTrue(TraceContext.current().isEmpty());
                    node.ifPresent(context -> assertNull(calls.putIfAbsent(context, run)));
                    return new State(state.left() - 1, run.output());
                }).route("review", state -> state.left() == 0 ? Workflow.END : "review");
        if (record) builder.traceTo(trace -> workflows.put(trace.runId(), trace));
        return builder.build();
    }

    private RunResult invoke(String message) {
        var leaf = Tool.define("leaf", "secret-leaf", Empty.class, String.class, (owner, input) -> {
            leaves.add(TraceContext.current().orElseThrow());
            return "secret-value";
        });
        var writer = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("same", "leaf", "{}"))),
                ModelResponse.text("secret-draft"));
        var delegated = AgentSpec.builder().name(child.agentId()).instructions("secret-rules")
                .model(writer).tools(leaf).build();
        // A sibling in the same step makes an incorrect position observable in the joined tree.
        var helper = Tool.define("lookup", "secret-lookup", Empty.class, String.class, (owner, input) -> "secret-note");
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("first", "lookup", "{}"),
                        new ToolCall("same", DelegationCatalog.DELEGATE, """
                                {"target":"writer","task":"secret-task"}
                                """))), ModelResponse.text("secret-answer"));
        var agent = AgentSpec.builder().name(parent.agentId()).model(model).tools(helper).delegates(delegated).build();
        var input = RunRequest.builder().identity(identity).sessionId(parent.sessionId()).input(message).build();
        try (var runtime = AgentRuntime.builder().telemetry(Telemetry.metadata(store))
                .maxParallelTools(2).authorization(a -> true).build()) {
            var result = runtime.run(agent, input);
            model.assertExhausted();
            writer.assertExhausted();
            var link = result.children().getFirst().link();
            assertEquals(2, link.position());
            assertEquals("secret-draft", ((ToolResult.Success) result.steps().getFirst()
                    .toolResults().get(1).result()).content());
            assertTrue(store.find(parent, link.runId()).isEmpty());
            assertTrue(store.find(child, result.runId()).isEmpty());
            return result;
        }
    }
}
