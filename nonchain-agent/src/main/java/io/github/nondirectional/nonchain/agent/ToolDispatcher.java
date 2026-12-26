package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.model.ToolSchema;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Function;

/** Discover a new snapshot for each step. Registration and execution are internal to the runtime. */
@FunctionalInterface
interface ToolDispatcher {
    ToolResult.Denied UNAVAILABLE = new ToolResult.Denied(ToolResult.DenialCode.TOOL_NOT_AVAILABLE);
    ToolDispatcher NONE = run -> new Snapshot(List.of(), ignored -> UNAVAILABLE);

    Snapshot discover(Run run);

    record Snapshot(List<ToolSchema> schemas, Function<ToolCall, ToolResult> handler) {
        public Snapshot {
            schemas = List.copyOf(schemas);
            Objects.requireNonNull(handler, "handler");
        }

        List<ToolAction> execute(Run run, int step, long modelSpan, List<ToolCall> calls) {
            var actions = new ArrayList<ToolAction>(calls.size());
            for (var call : calls) {
                actions.add(executeOne(run, step, modelSpan, actions.size() + 1, call));
            }
            return actions;
        }

        ToolAction executeOne(Run run, int step, long modelSpan, int position, ToolCall call) {
            run.observeCancellation();
            if (run.signalFailure() != null) {
                return new ToolAction(call.id(), new ToolResult.Failed());
            }
            var outcome = RunEvent.ToolOutcome.FAILED;
            try (var span = run.recorder.tool(modelSpan, step, position)) {
                run.emit(new RunEvent.ToolStarted(run.id, step, position));
                var result = invoke(run, call);
                if (result instanceof ToolResult.Cancelled) {
                    run.control.cancel();
                } else {
                    run.observeCancellation();
                }
                span.toolResult(call, result);
                outcome = switch (result) {
                    case ToolResult.Success ignored -> RunEvent.ToolOutcome.SUCCEEDED;
                    case ToolResult.Denied ignored -> RunEvent.ToolOutcome.DENIED;
                    case ToolResult.Failed ignored -> RunEvent.ToolOutcome.FAILED;
                    case ToolResult.Cancelled ignored -> RunEvent.ToolOutcome.CANCELLED;
                };
                return new ToolAction(call.id(), result);
            } finally {
                run.emit(new RunEvent.ToolFinished(run.id, step, position, outcome));
            }
        }

        private ToolResult invoke(Run run, ToolCall call) {
            if (run.observeCancellation()) {
                return new ToolResult.Cancelled();
            }
            if (run.signalFailure() != null) {
                return new ToolResult.Failed();
            }
            try {
                if (schemas.stream().noneMatch(schema -> schema.name().equals(call.name()))) {
                    return UNAVAILABLE;
                }
                return Objects.requireNonNull(handler.apply(call));
            } catch (CancellationException cancelled) {
                return new ToolResult.Cancelled();
            } catch (RuntimeException failure) {
                return new ToolResult.Failed();
            }
        }
    }
}
