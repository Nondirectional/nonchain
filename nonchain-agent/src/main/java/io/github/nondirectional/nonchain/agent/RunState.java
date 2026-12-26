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
    private final List<Message> messages = new ArrayList<>();
    private final List<Step> steps = new ArrayList<>();
    private Optional<TokenUsage> usage = Optional.empty();
    private OptionalLong window = OptionalLong.empty();
    private String output = "";
    private StringBuilder inFlight;

    RunState(AgentSpec spec, RunRequest request, Session session) {
        initialize(spec, request, session);
    }

    void initialize(AgentSpec spec, RunRequest request, Session session) {
        messages.clear();
        if (!spec.instructions().isBlank()) {
            messages.add(Message.system(spec.instructions()));
        }
        messages.addAll(session.transcript().entries());
        messages.add(request.input());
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
            messages.add(Message.user(message));
        }
    }

    void wrapUp() {
        messages.add(Message.user("已达轮数上限，请立即收尾输出最终结果。"));
    }

    void beginCall() {
        inFlight = new StringBuilder();
    }

    void appendText(String value) {
        inFlight.append(value);
    }

    void record(Step step) {
        if (step.number() != completedSteps() + 1) {
            throw new IllegalStateException("Out-of-order step");
        }
        var response = step.response();
        var reported = response.usage();
        try {
            usage = steps.isEmpty() ? reported : usage.flatMap(total -> reported.map(total::plus));
        } catch (ArithmeticException overflow) {
            usage = Optional.empty();
        }
        steps.add(step);
        messages.add(response.asMessage());
        for (var action : step.toolResults()) {
            messages.add(action.asMessage());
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
        return new RunResult(id, status, available, steps, total, window, failure);
    }
}
