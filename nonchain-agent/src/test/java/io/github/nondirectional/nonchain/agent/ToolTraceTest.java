package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static io.github.nondirectional.nonchain.agent.TraceFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class ToolTraceTest {
    @Test
    void serialActionsEachHaveTheirOwnSpanUnderTheFirstModelCall() {
        var store = new InMemoryTraceStore(2);
        var observed = new ArrayList<TraceContext>();
        var model = ScriptedChatModel.of(ModelResponse.tools(calls()), DONE);
        var run = run(model, input().build(), Telemetry.metadata(store));
        var result = execute(run, ignored -> new ToolDispatcher.Snapshot(List.of(SCHEMA), call -> {
            observed.add(TraceContext.current().orElseThrow());
            return new ToolResult.Success(call.id());
        }));
        assertEquals(RunStatus.COMPLETED, result.status());
        var trace = store.find(run.session.key(), run.id).orElseThrow();
        var spans = checkTools(trace);
        assertEquals(spans.stream().map(s -> new TraceContext(run.id, s.id())).toList(), observed);
        assertTrue(TraceContext.current().isEmpty());
    }

    @Test
    @Timeout(10)
    void threeConcurrentWorkersUseTheExplicitParentAndRestoreTheirOwnContexts() throws Exception {
        var store = new InMemoryTraceStore(1);
        var inspected = ConcurrentHashMap.<TraceContext>newKeySet();
        var request = input().cancellation(() -> {
            TraceContext.current().ifPresent(inspected::add);
            return false;
        }).build();
        var run = run(ScriptedChatModel.of(), request, Telemetry.metadata(store));
        var calls = calls();
        var response = ModelResponse.tools(calls);
        var observed = ConcurrentHashMap.<TraceContext>newKeySet();
        var entered = new CountDownLatch(calls.size());
        var tools = new ToolDispatcher.Snapshot(List.of(SCHEMA), call -> {
            observed.add(TraceContext.current().orElseThrow());
            entered.countDown();
            try {
                assertTrue(entered.await(4, TimeUnit.SECONDS));
            } catch (InterruptedException interrupted) {
                throw new AssertionError(interrupted);
            }
            return new ToolResult.Success("ok");
        });
        run.control.begin();
        var root = run.recorder.enter();
        try (root; var pool = Executors.newFixedThreadPool(calls.size())) {
            var parent = run.recorder.model(1);
            try (parent) {
                parent.modelResponse(ModelRequest.user("synthetic"), 1, response, false);
            }
            var actions = new ArrayList<Future<ToolAction>>();
            for (int i = 0; i < calls.size(); i++) {
                int index = i;
                actions.add(pool.submit(() -> {
                    var prior = new TraceContext(RunId.create(), 7);
                    var scope = new TraceScope(prior);
                    try (scope) {
                        var value = tools.executeOne(run, 1, parent.id, index + 1, calls.get(index));
                        assertEquals(prior, TraceContext.current().orElseThrow());
                        return value;
                    }
                }));
            }
            var results = new ArrayList<ToolAction>();
            for (var action : actions) {
                results.add(action.get());
            }
            run.state.record(new Step(1, response, results));
            assertEquals(1, TraceContext.current().orElseThrow().spanId());
        }
        run.finish(run.state.finish(run.id, RunStatus.STEP_LIMIT_REACHED));
        var trace = store.find(run.session.key(), run.id).orElseThrow();
        var spans = checkTools(trace);
        assertEquals(3, observed.size());
        assertEquals(observed, inspected);
        assertTrue(spans.stream().allMatch(s -> observed.contains(new TraceContext(run.id, s.id()))));
        assertTrue(TraceContext.current().isEmpty());
    }

    private static List<TraceSpan> checkTools(RunTrace trace) {
        var spans = trace.spans().stream().filter(s -> s.kind() == TraceSpan.Kind.TOOL).toList();
        assertEquals(3, spans.size());
        assertEquals(List.of(1, 2, 3), spans.stream().map(TraceSpan::position).sorted().toList());
        assertTrue(spans.stream().allMatch(s -> s.outcome() == TraceSpan.Outcome.OK && s.step() == 1
                && s.parentId() == trace.spans().get(1).id()));
        assertFalse(TraceCodec.encode(trace).contains("sensitive-"));
        return spans;
    }

    private static List<ToolCall> calls() {
        return List.of(CALL, new ToolCall("2", "lookup", "{}"), new ToolCall("3", "lookup", "{}"));
    }
}
