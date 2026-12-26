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

        List<ToolAction> execute(Run run, List<ToolCall> calls) {
            var actions = new ArrayList<ToolAction>(calls.size());
            boolean cancelled = false;
            for (var call : calls) {
                var result = cancelled ? new ToolResult.Cancelled() : invoke(run, call);
                cancelled = result instanceof ToolResult.Cancelled;
                actions.add(new ToolAction(call.id(), result));
            }
            return actions;
        }

        private ToolResult invoke(Run run, ToolCall call) {
            try {
                run.request.cancellation().throwIfCancelled();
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
