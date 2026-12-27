package io.github.nondirectional.nonchain.workflow;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Supplier;

/** One workflow root and the ordered spans of nodes actually started. */
public record WorkflowTrace<S>(RunId runId, Optional<Context> parent, String name, String startAt,
                               List<Node<S>> nodes, Optional<WorkflowFailure.Code> failure) {
    private static final ThreadLocal<Context> CURRENT = new ThreadLocal<>();

    public enum Recording { METADATA, ALLOW_STATE }

    /** The run ID identifies the parent root. Step numbers start at one, including repeated node names. */
    public record Context(RunId runId, int step) {
        public Context {
            Objects.requireNonNull(runId, "runId");
            if (step <= 0) {
                throw new IllegalArgumentException("Expected a positive step");
            }
        }
    }

    public record Node<S>(Context context, String name, Optional<S> input, Optional<S> output,
                          Optional<WorkflowFailure.Code> failure) {
        public Node {
            Objects.requireNonNull(context, "context");
            Objects.requireNonNull(name, "name");
            Objects.requireNonNull(input, "input");
            Objects.requireNonNull(output, "output");
            Objects.requireNonNull(failure, "failure");
        }

        @Override
        public String toString() {
            return "Node[context=" + context + ", failure=" + failure + "]";
        }
    }

    public WorkflowTrace {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(parent, "parent");
        Objects.requireNonNull(name, "name");
        Objects.requireNonNull(startAt, "startAt");
        Objects.requireNonNull(failure, "failure");
        nodes = List.copyOf(nodes);
        for (int i = 0; i < nodes.size(); i++) {
            var context = nodes.get(i).context();
            if (!context.runId().equals(runId) || context.step() != i + 1) {
                throw new IllegalArgumentException("Node spans must belong to their root in execution order");
            }
        }
    }

    /** Visible inside the current traced action or route, on its calling thread only. */
    public static Optional<Context> current() {
        return Optional.ofNullable(CURRENT.get());
    }

    static <T> T inContext(Context next, Supplier<T> action) {
        var previous = CURRENT.get();
        set(next);
        try {
            return action.get();
        } finally {
            set(previous);
        }
    }

    private static void set(Context context) {
        if (context == null) {
            CURRENT.remove();
        } else {
            CURRENT.set(context);
        }
    }

    @Override
    public String toString() {
        return "WorkflowTrace[runId=" + runId + ", nodeCount=" + nodes.size() + ", failure=" + failure + "]";
    }
}
