package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.TokenUsage;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.OptionalLong;

/** Exportable trace. Session ownership is enforced by the store, never encoded into this value. */
public record RunTrace(RunId runId, RunStatus status, int completedSteps, OptionalLong contextWindow,
                       Optional<TokenUsage> usage, Optional<RunFailure> failure, List<TraceSpan> spans) {
    public RunTrace {
        Objects.requireNonNull(runId, "runId");
        Objects.requireNonNull(usage, "usage");
        spans = List.copyOf(spans);
        if (completedSteps < 0 || contextWindow.orElse(1) < 1 || !status.terminal()
                || (status == RunStatus.FAILED) != failure.isPresent()) {
            throw new IllegalArgumentException("Inconsistent trace metadata");
        }
        if (spans.isEmpty() || spans.getFirst().kind() != TraceSpan.Kind.RUN
                || spans.getFirst().outcome() != TraceSpan.outcome(status)) {
            throw new IllegalArgumentException("Missing or inconsistent root span");
        }
        validateTree(spans);
    }

    private static void validateTree(List<TraceSpan> spans) {
        var byId = new HashMap<Long, TraceSpan>();
        var steps = new HashSet<Integer>();
        var compactions = new HashSet<Integer>();
        var actions = new HashSet<Long>();
        var root = spans.getFirst();
        for (var span : spans) {
            var parent = byId.get(span.parentId());
            boolean valid = switch (span.kind()) {
                case RUN -> span == root;
                case MODEL -> parent == root && steps.add(span.step());
                case COMPACTION -> parent == root && !steps.contains(span.step()) && compactions.add(span.step());
                case TOOL -> parent != null && parent.kind() == TraceSpan.Kind.MODEL && parent.step() == span.step()
                        && actions.add(ToolAction.index(span.step(), span.position()));
            };
            if (!valid || byId.put(span.id(), span) != null) {
                throw new IllegalArgumentException("Invalid trace parent or duplicate operation");
            }
        }
    }

    @Override
    public String toString() {
        return "RunTrace[runId=" + runId + ", status=" + status + ", spans=" + spans.size() + "]";
    }
}
