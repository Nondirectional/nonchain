package io.github.nondirectional.nonchain.workflow;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.UnaryOperator;

/**
 * Reusable, synchronous workflow. All shared functions must support concurrent calls.
 * Use immutable state or supply an independent snapshot for each observation.
 */
public final class Workflow<S> {
    /** A route may return this reserved name to finish without starting another node. */
    public static final String END = "__END__";

    final String name;
    final String start;
    final Consumer<WorkflowTrace<S>> trace;
    final UnaryOperator<S> redact;
    final int maxSteps;
    final Map<String, UnaryOperator<S>> steps;
    final Map<String, Function<S, String>> routes;
    final List<Consumer<WorkflowEvent<S>>> listeners;
    final BiConsumer<WorkflowFailure, Throwable> diagnostics;
    final UnaryOperator<S> snapshot;

    private Workflow(Builder<S> builder) {
        name = builder.name;
        start = builder.start;
        trace = builder.trace;
        redact = builder.redact;
        maxSteps = builder.maxSteps;
        steps = Map.copyOf(builder.steps);
        routes = Map.copyOf(builder.routes);
        listeners = List.copyOf(builder.listeners);
        diagnostics = builder.diagnostics;
        snapshot = builder.snapshot;
    }

    public static <S> Builder<S> builder() {
        return new Builder<>();
    }

    public WorkflowResult<S> run(S initial) {
        return run(initial, WorkflowTrace.Recording.METADATA);
    }

    /** Recording state requires both per-run consent and a configured redaction policy. */
    public WorkflowResult<S> run(S initial, WorkflowTrace.Recording recording) {
        var execution = new WorkflowExecution<>(this, Objects.requireNonNull(initial, "initial"),
                Objects.requireNonNull(recording, "recording"));
        return WorkflowTrace.inContext(null, execution::execute);
    }

    public static final class Builder<S> {
        private String name = "workflow";
        private String start;
        private Consumer<WorkflowTrace<S>> trace;
        private UnaryOperator<S> redact;
        private int maxSteps = 1000;
        private final Map<String, UnaryOperator<S>> steps = new HashMap<>();
        private final Map<String, Function<S, String>> routes = new HashMap<>();
        private final List<Consumer<WorkflowEvent<S>>> listeners = new ArrayList<>();
        private BiConsumer<WorkflowFailure, Throwable> diagnostics = (failure, cause) -> {};
        private UnaryOperator<S> snapshot = UnaryOperator.identity();

        private Builder() {}

        public Builder<S> name(String label) {
            if (label.isBlank()) {
                throw new IllegalArgumentException("Workflow name is blank");
            }
            name = label;
            return this;
        }

        /** Write one trace at the end of a run. Names must be safe, static metadata. */
        public Builder<S> traceTo(Consumer<WorkflowTrace<S>> receiver) {
            trace = Objects.requireNonNull(receiver, "receiver");
            return this;
        }

        /** Transform independent copies before recording. Failure drops state from the entire trace. */
        public Builder<S> redactState(UnaryOperator<S> policy) {
            redact = Objects.requireNonNull(policy, "policy");
            return this;
        }

        public Builder<S> startAt(String node) {
            start = nodeName(node);
            return this;
        }

        public Builder<S> maxSteps(int limit) {
            if (limit < 1) {
                throw new IllegalArgumentException("maxSteps must be positive, got " + limit);
            }
            maxSteps = limit;
            return this;
        }

        public Builder<S> step(String node, UnaryOperator<S> action) {
            if (steps.putIfAbsent(nodeName(node), Objects.requireNonNull(action, "action")) != null) {
                throw new IllegalStateException("Duplicate node " + node);
            }
            return this;
        }

        /** Select a destination from the new state. Routing functions must not mutate the state. */
        public Builder<S> route(String from, Function<S, String> route) {
            if (routes.putIfAbsent(nodeName(from), Objects.requireNonNull(route, "route")) != null) {
                throw new IllegalStateException("Duplicate exit for node " + from);
            }
            return this;
        }

        public Builder<S> end(String node) {
            return route(node, ignored -> END);
        }

        /** Supply a non-mutating copy operation for state that contains mutable data. */
        public Builder<S> snapshot(UnaryOperator<S> copy) {
            snapshot = Objects.requireNonNull(copy, "copy");
            return this;
        }

        public Builder<S> onEvent(Consumer<WorkflowEvent<S>> listener) {
            listeners.add(Objects.requireNonNull(listener, "listener"));
            return this;
        }

        /** Trusted channel for original exceptions. The public failure only carries location and category. */
        public Builder<S> diagnostics(BiConsumer<WorkflowFailure, Throwable> receiver) {
            diagnostics = Objects.requireNonNull(receiver, "receiver");
            return this;
        }

        public Workflow<S> build() {
            if (!steps.containsKey(start)) {
                throw new IllegalStateException("A registered start node is required");
            }
            if (!steps.keySet().equals(routes.keySet())) {
                throw new IllegalStateException("Every step requires exactly one route or end");
            }
            return new Workflow<>(this);
        }

        private static String nodeName(String name) {
            if (name.isBlank() || END.equals(name)) {
                throw new IllegalArgumentException("Node name is blank or reserved");
            }
            return name;
        }
    }
}
