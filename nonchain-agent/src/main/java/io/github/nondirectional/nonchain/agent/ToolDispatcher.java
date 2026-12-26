package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.model.ToolSchema;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.Function;

/** A new snapshot for every model step. Only admitted operations publish execution events. */
@FunctionalInterface
interface ToolDispatcher {
    ToolResult.Denied UNAVAILABLE = new ToolResult.Denied(ToolResult.DenialCode.TOOL_NOT_AVAILABLE);
    ToolDispatcher NONE = run -> new Snapshot(List.of(), ignored -> UNAVAILABLE);

    Snapshot discover(Run run);

    @FunctionalInterface
    interface Factory {
        Prepared prepare(Run run, int step, int position, ToolCall call);
    }

    sealed interface Prepared {}

    record Stop(ToolResult result) implements Prepared {}

    @FunctionalInterface
    non-sealed interface Action extends Prepared {
        ToolResult execute() throws Exception;
    }

    record Snapshot(List<ToolSchema> schemas, Factory factory, int parallelism) {
        public Snapshot {
            schemas = List.copyOf(schemas);
            Objects.requireNonNull(factory, "factory");
            if (parallelism < 1) {
                throw new IllegalArgumentException("Tool concurrency limit must be positive");
            }
        }

        Snapshot(List<ToolSchema> schemas, Function<ToolCall, ToolResult> handler) {
            this(schemas, (run, step, position, call) -> (Action) () -> handler.apply(call), 1);
        }

        List<ToolAction> execute(Run run, int step, long modelSpan, List<ToolCall> calls) {
            if (parallelism > 1 && calls.size() > 1) {
                return ParallelTools.execute(run, calls.size(), parallelism,
                        index -> executeOne(run, step, modelSpan, index + 1, calls.get(index)));
            }
            var actions = new ArrayList<ToolAction>(calls.size());
            for (var call : calls) {
                actions.add(executeOne(run, step, modelSpan, actions.size() + 1, call));
            }
            return actions;
        }

        @SuppressWarnings("removal")
        ToolAction executeOne(Run run, int step, long modelSpan, int position, ToolCall call) {
            if (!run.control.workersFailed()) {
                run.observeCancellation();
            }
            if (run.control.workersFailed()) {
                return new ToolAction(call.id(), new ToolResult.Failed());
            }
            boolean started = false;
            var outcome = RunEvent.ToolOutcome.FAILED;
            try (var span = run.recorder.tool(modelSpan, step, position)) {
                ToolResult result;
                try {
                    var prepared = prepare(run, step, position, call);
                    if (prepared instanceof Action action) {
                        started = true;
                        run.emit(new RunEvent.ToolStarted(run.id, step, position));
                        var stopped = stopped(run);
                        result = stopped != null ? stopped : Objects.requireNonNull(action.execute());
                    } else {
                        result = ((Stop) prepared).result();
                    }
                } catch (VirtualMachineError | ThreadDeath fatal) {
                    throw fatal;
                } catch (CancellationException cancelled) {
                    result = new ToolResult.Cancelled();
                } catch (Throwable failed) {
                    result = new ToolResult.Failed();
                }
                if (result instanceof ToolResult.Cancelled) {
                    run.control.cancel();
                    if (run.control.workersFailed()) {
                        // A peer can observe a broken host signal as a cooperative stop.
                        result = new ToolResult.Failed();
                    }
                }
                // A cooperative stop may coincide with real host cancellation. Decide before any observer.
                run.observeCancellation();
                span.toolResult(call, result);
                outcome = switch (result) {
                    case ToolResult.Success ignored -> RunEvent.ToolOutcome.SUCCEEDED;
                    case ToolResult.Denied denied -> {
                        run.emit(new RunEvent.ToolDenied(run.id, step, position, denied.code()));
                        yield RunEvent.ToolOutcome.DENIED;
                    }
                    case ToolResult.Failed ignored -> RunEvent.ToolOutcome.FAILED;
                    case ToolResult.Cancelled ignored -> RunEvent.ToolOutcome.CANCELLED;
                };
                return new ToolAction(call.id(), result);
            } finally {
                if (started) {
                    run.emit(new RunEvent.ToolFinished(run.id, step, position, outcome));
                }
            }
        }

        private Prepared prepare(Run run, int step, int position, ToolCall call) {
            if (run.control.cancelled()) {
                return new Stop(new ToolResult.Cancelled());
            }
            if (schemas.stream().noneMatch(schema -> schema.name().equals(call.name()))) {
                return new Stop(UNAVAILABLE);
            }
            return factory.prepare(run, step, position, call);
        }
    }

    static ToolResult stopped(Run run) {
        if (run.observeCancellation()) {
            return new ToolResult.Cancelled();
        }
        return run.control.workersFailed() ? new ToolResult.Failed() : null;
    }
}
