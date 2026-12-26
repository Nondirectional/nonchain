package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;

import java.util.List;
import java.util.Objects;

/** One completed model interaction. Numbering restarts at one in each run. */
public record Step(int number, ModelResponse response, List<ToolAction> toolResults) {
    public Step {
        if (number <= 0) {
            throw new IllegalArgumentException("Step numbers start at one");
        }
        Objects.requireNonNull(response, "response");
        toolResults = List.copyOf(toolResults);
        if (toolResults.size() != response.toolCalls().size()) {
            throw new IllegalArgumentException("One result required for each tool call");
        }
        for (int i = 0; i < toolResults.size(); i++) {
            if (!response.toolCalls().get(i).id().equals(toolResults.get(i).callId())) {
                throw new IllegalArgumentException("Tool results must follow call order");
            }
        }
    }

    @Override
    public String toString() {
        return "Step[number=" + number + ", stopReason=" + response.stopReason() + "]";
    }
}
