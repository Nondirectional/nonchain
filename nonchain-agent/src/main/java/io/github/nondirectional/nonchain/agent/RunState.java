package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.TokenUsage;

import java.util.ArrayList;
import java.util.Collections;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/** Owned by the thread advancing one run. Results receive a snapshot. */
final class RunState {
    final RunEffects effects = new RunEffects();
    private final String instructions;
    private final ChildRuns children;
    private final Set<Message> receipts;
    // Only this run's interactions and temporary prompts. Prior conversations stay in the loaded Session.
    private final List<Message> messages = new ArrayList<>();
    private final List<Message> additions = new ArrayList<>();
    private final List<Step> steps = new ArrayList<>();
    private final List<TokenEstimate> estimates = new ArrayList<>();
    private int summaryCalls;
    private Optional<TokenUsage> usage = Optional.empty();
    private OptionalLong window = OptionalLong.empty();
    private String output = "";
    private StringBuilder inFlight;
    private boolean joined;

    RunState(AgentSpec spec, RunRequest request, ChildRuns children) {
        this.children = children;
        receipts = children == null ? Set.of() : Collections.newSetFromMap(new IdentityHashMap<>());
        instructions = spec.instructions();
        interact(request.input());
    }

    private void interact(Message message) {
        additions.add(message);
        messages.add(message);
    }

    /** A single batch of new interactions, without instructions, old history or synthetic prompts. */
    List<Message> additions() {
        return List.copyOf(additions);
    }

    /** This request's recording permission does not apply to earlier conversations. */
    List<Message> recordable() {
        if (instructions.isBlank()) {
            return additions();
        }
        var current = new ArrayList<Message>(additions.size() + 1);
        current.add(Message.system(instructions));
        current.addAll(additions);
        return List.copyOf(current);
    }

    void contextWindow(OptionalLong value) {
        window = value;
    }

    int completedSteps() {
        return steps.size();
    }

    int messageCount() {
        return messages.size();
    }

    List<Message> messages() {
        return List.copyOf(messages);
    }

    void addSteering(List<String> steering) {
        for (var message : steering) {
            interact(Message.user(message));
        }
    }

    /** Delivery is temporary context. The original call and its immediate reply are already paired. */
    void join(ChildLink link, ToolResult result) {
        String outcome = switch (result) {
            case ToolResult.Success ignored -> "COMPLETED";
            case ToolResult.Failed ignored -> "FAILED";
            case ToolResult.Denied ignored -> "DENIED";
            case ToolResult.Cancelled ignored -> "CANCELLED";
        };
        String value = switch (result) {
            case ToolResult.Executed executed -> executed.content();
            case ToolResult.Denied denied -> denied.code().name();
            case ToolResult.Cancelled ignored -> "TOOL_CANCELLED";
        };
        messages.add(Message.user("[Delegated result]\n"
                + StoredJson.write(List.of(link.runId().toString(), outcome, value))));
        joined = true;
    }

    boolean hasJoinedResults() {
        return joined;
    }

    void wrapUp() {
        messages.add(Message.user("已达轮数上限，请立即收尾输出最终结果。"));
    }

    void measured(TokenEstimate estimate) {
        estimates.add(estimate);
    }

    void beginCall() {
        inFlight = new StringBuilder();
    }

    void appendText(String value) {
        inFlight.append(value);
    }

    int modelCalls() {
        return steps.size() + summaryCalls;
    }

    int attemptedCalls() {
        return modelCalls() + (inFlight == null ? 0 : 1);
    }

    void recordSummary(Optional<TokenUsage> reported) {
        addUsage(reported);
        summaryCalls++;
    }

    private void addUsage(Optional<TokenUsage> reported) {
        try {
            usage = modelCalls() == 0 ? reported : usage.flatMap(total -> reported.map(total::plus));
        } catch (ArithmeticException overflow) {
            usage = Optional.empty();
        }
    }

    boolean isBackgroundReceipt(Message message) {
        return receipts.contains(message);
    }

    void record(Step step) {
        if (step.number() != completedSteps() + 1) {
            throw new IllegalStateException("Out-of-order step");
        }
        var response = step.response();
        addUsage(response.usage());
        steps.add(step);
        interact(response.asMessage());
        for (int i = 0; i < step.toolResults().size(); i++) {
            var message = step.toolResults().get(i).asMessage();
            // Later calls can reuse the same ID and content. Protect only this exact receipt.
            if (children != null && children.isReceipt(step.number(), i + 1, message.text())) {
                receipts.add(message);
            }
            interact(message);
        }
        if (!response.text().isEmpty()) {
            output = response.text();
        }
        inFlight = null;
    }

    RunResult finish(RunId id, RunStatus status) {
        return result(id, status, Optional.empty());
    }

    RunResult fail(RunId id, RunFailure failure) {
        return result(id, RunStatus.FAILED, Optional.of(failure));
    }

    private RunResult result(RunId id, RunStatus status, Optional<RunFailure> failure) {
        var available = inFlight == null || inFlight.isEmpty() ? output : inFlight.toString();
        if (status == RunStatus.COMPLETED) {
            available = steps.getLast().response().text();
        }
        var total = inFlight == null ? usage : Optional.<TokenUsage>empty();
        return new RunResult(id, status, available, steps, total, window, failure, effects.snapshot(), estimates);
    }
}
