package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.TokenUsage;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

/** Owned by the thread advancing one run. Results receive a snapshot. */
final class RunState {
    final RunEffects effects = new RunEffects();
    private final String instructions;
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

    RunState(AgentSpec spec, RunRequest request) {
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

    void record(Step step) {
        if (step.number() != completedSteps() + 1) {
            throw new IllegalStateException("Out-of-order step");
        }
        var response = step.response();
        addUsage(response.usage());
        steps.add(step);
        interact(response.asMessage());
        for (var action : step.toolResults()) {
            interact(action.asMessage());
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
