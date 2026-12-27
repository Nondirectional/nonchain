package io.github.nondirectional.nonchain.workflow;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

/** Per-run trace data. Nothing escapes until the final recording policy decision is known. */
final class WorkflowRecorder<S> {
    private final Workflow<S> flow;
    private final RunId runId;
    private final Optional<WorkflowTrace.Context> parent = WorkflowTrace.current();
    private final List<WorkflowTrace.Node<S>> nodes = new ArrayList<>();
    private final boolean includeState;
    private boolean discardState;

    WorkflowRecorder(Workflow<S> flow, RunId runId, WorkflowTrace.Recording mode) {
        this.flow = flow;
        this.runId = runId;
        includeState = flow.redact != null && mode == WorkflowTrace.Recording.ALLOW_STATE;
    }

    @SuppressWarnings("removal")
    Optional<S> capture(S state) {
        if (!includeState || discardState) {
            return Optional.empty();
        }
        try {
            var copy = Objects.requireNonNull(flow.snapshot.apply(state));
            var redacted = Objects.requireNonNull(flow.redact.apply(copy));
            return Optional.of(flow.snapshot.apply(redacted));
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable unavailable) {
            discardState = true;
            return Optional.empty();
        }
    }

    void add(WorkflowTrace.Context context, String name, Optional<S> input, Optional<S> output,
             WorkflowFailure failure) {
        nodes.add(new WorkflowTrace.Node<>(context, name, input, output, code(failure)));
    }

    void publish(WorkflowFailure failure) {
        if (discardState || failure != null && failure.code() == WorkflowFailure.Code.SNAPSHOT_FAILED) {
            nodes.replaceAll(node -> new WorkflowTrace.Node<>(node.context(), node.name(),
                    Optional.empty(), Optional.empty(), node.failure()));
        }
        flow.trace.accept(new WorkflowTrace<>(runId, parent, flow.name, flow.start, nodes, code(failure)));
    }

    private static Optional<WorkflowFailure.Code> code(WorkflowFailure error) {
        return Optional.ofNullable(error).map(WorkflowFailure::code);
    }
}
