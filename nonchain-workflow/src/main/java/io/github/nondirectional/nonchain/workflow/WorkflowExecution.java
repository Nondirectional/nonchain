package io.github.nondirectional.nonchain.workflow;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static io.github.nondirectional.nonchain.workflow.WorkflowEvent.Type.*;
import static io.github.nondirectional.nonchain.workflow.WorkflowFailure.Code.*;

/** Mutable execution data is never retained by the workflow definition. */
final class WorkflowExecution<S> {
    private final Workflow<S> flow;
    private final RunId id = RunId.create();
    private final List<S> history = new ArrayList<>();
    private final List<String> completed = new ArrayList<>();
    private final WorkflowRecorder<S> recorder;
    private S state;
    private WorkflowFailure failure;

    WorkflowExecution(Workflow<S> flow, S initial, WorkflowTrace.Recording mode) {
        recorder = flow.trace == null ? null : new WorkflowRecorder<>(flow, id, mode);
        this.flow = flow;
        state = initial;
    }

    @SuppressWarnings("removal")
    WorkflowResult<S> execute() {
        String next = flow.start;
        try {
            history.add(snapshot());
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable cause) {
            emit(WORKFLOW_START, null);
            fail(next, SNAPSHOT_FAILED, cause);
            return finish(cause);
        }
        emit(WORKFLOW_START, null);
        while (!Workflow.END.equals(next)) {
            if (completed.size() == flow.maxSteps) {
                fail(next, STEP_LIMIT, null);
                break;
            }
            var node = next;
            var action = flow.steps.get(node);
            if (action == null) {
                fail(node, UNKNOWN_NODE, null);
                break;
            }
            var context = recorder == null ? null : new WorkflowTrace.Context(id, completed.size() + 1);
            var input = recorder == null ? Optional.<S>empty() : recorder.capture(state);
            var output = Optional.<S>empty();
            emit(NODE_START, node);
            var phase = NODE_FAILED;
            Throwable error = null;
            try {
                state = Objects.requireNonNull(WorkflowTrace.inContext(context, () -> action.apply(state)),
                        "step result");
                completed.add(node);
                phase = SNAPSHOT_FAILED;
                history.add(snapshot());
                if (recorder != null) {
                    output = recorder.capture(state);
                }
                emit(NODE_END, node);
                phase = ROUTE_FAILED;
                next = WorkflowTrace.inContext(context, () -> flow.routes.get(node).apply(state));
                if (next == null || next.isBlank()) {
                    throw new IllegalStateException("Route returned no destination");
                }
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable cause) {
                fail(node, phase, cause);
                error = cause;
            }
            if (recorder != null) {
                recorder.add(context, node, input, output, failure);
            }
            if (error != null) {
                return finish(error);
            }
        }
        return finish(null);
    }

    private WorkflowResult<S> finish(Throwable cause) {
        emit(WORKFLOW_END, null);
        if (recorder != null) {
            observe(() -> recorder.publish(failure));
        }
        if (cause instanceof Error error) {
            throw error;
        }
        return new WorkflowResult<>(id, state, history, completed, Optional.ofNullable(failure));
    }

    private void fail(String node, WorkflowFailure.Code code, Throwable cause) {
        failure = new WorkflowFailure(id, node, code, flow.maxSteps);
        if (cause != null) {
            observe(() -> flow.diagnostics.accept(failure, cause));
        }
        emit(NODE_ERROR, node);
        emit(WORKFLOW_ERROR, null);
    }

    private S snapshot() {
        return Objects.requireNonNull(flow.snapshot.apply(state), "snapshot");
    }

    @SuppressWarnings("removal")
    private Optional<S> eventSnapshot() {
        if (history.isEmpty() || failure != null && failure.code() == SNAPSHOT_FAILED) {
            return Optional.empty();
        }
        try {
            return Optional.of(snapshot());
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable unavailable) {
            return Optional.empty();
        }
    }

    private void emit(WorkflowEvent.Type type, String node) {
        for (var listener : flow.listeners) {
            var event = new WorkflowEvent<>(id, type, Optional.ofNullable(node), eventSnapshot(),
                    Optional.ofNullable(failure), type == WORKFLOW_END ? completed : List.of());
            observe(() -> listener.accept(event));
        }
    }

    @SuppressWarnings("removal")
    private static void observe(Runnable observer) {
        try {
            observer.run();
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable ignored) {
            // A failed observer must not change the workflow or suppress another subscription.
        }
    }
}
