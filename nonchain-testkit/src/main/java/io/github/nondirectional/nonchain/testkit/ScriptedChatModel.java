package io.github.nondirectional.nonchain.testkit;

import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelDelta;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * A finite, offline script. Each dispatch consumes one step, including a step that throws.
 * Calls are numbered from one in dispatch order. Use synthetic inputs: calls retain their data.
 */
public final class ScriptedChatModel extends AbstractChatModel {
    public record Call(int number, ModelRequest request, boolean streaming) {}

    @FunctionalInterface
    private interface Step {
        ModelResponse run(Call call, Consumer<ModelDelta> output);
    }

    private final List<Step> steps;
    private final List<Call> history = new ArrayList<>();

    private ScriptedChatModel(ModelConfig config, List<Step> steps) {
        super(config);
        this.steps = List.copyOf(steps);
    }

    public static Builder builder() {
        return new Builder();
    }

    public static ScriptedChatModel of(ModelResponse... responses) {
        var script = builder();
        for (var response : responses) {
            script.reply(response);
        }
        return script.build();
    }

    public List<Call> calls() {
        synchronized (history) {
            return List.copyOf(history);
        }
    }

    public int callCount() {
        synchronized (history) {
            return history.size();
        }
    }

    /** Check dispatch count after the callers have finished. */
    public void assertExhausted() {
        int actual = callCount();
        if (actual != steps.size()) {
            throw new AssertionError("Expected " + steps.size() + " model calls, got " + actual);
        }
    }

    @Override
    protected ModelResponse doGenerate(ModelRequest request) {
        return play(request, false, ignored -> {});
    }

    @Override
    protected ModelResponse doStream(ModelRequest request, Consumer<ModelDelta> listener) {
        return play(request, true, listener);
    }

    private ModelResponse play(ModelRequest request, boolean streaming, Consumer<ModelDelta> output) {
        request.throwIfCancelled();
        Call call;
        Step step;
        synchronized (history) {
            int index = history.size();
            call = new Call(index + 1, request, streaming);
            history.add(call);
            if (index >= steps.size()) {
                throw new AssertionError("Unexpected model call " + call.number());
            }
            step = steps.get(index);
        }
        // A step or listener may block until another call enters the same model.
        var response = step.run(call, output);
        request.throwIfCancelled();
        return response;
    }

    private static void emit(ModelResponse response, Consumer<ModelDelta> output) {
        var fragments = new ArrayList<ModelDelta.ToolFragment>();
        for (var tool : response.toolCalls()) {
            fragments.add(new ModelDelta.ToolFragment(fragments.size(), tool.id(), tool.name(), tool.arguments()));
        }
        ModelDelta.split(response.text(), response.thinking(), fragments, response.stopReason()).forEach(output);
    }

    public static final class Builder {
        private ModelConfig config = new ModelConfig("scripted",
                ModelCapabilities.of(8192, 4096, ModelCapabilities.Feature.values()));
        private final List<Step> steps = new ArrayList<>();

        private Builder() {}

        public Builder config(ModelConfig value) {
            config = Objects.requireNonNull(value, "config");
            return this;
        }

        /** Emit text, thinking, tool fragments and the finish marker from this response. */
        public Builder reply(ModelResponse response) {
            Objects.requireNonNull(response, "response");
            return respond(call -> response);
        }

        /** Replay the supplied deltas verbatim in stream mode, including any finish marker. */
        public Builder reply(ModelResponse response, List<ModelDelta> deltas) {
            Objects.requireNonNull(response, "response");
            var snapshot = List.copyOf(deltas);
            steps.add((call, output) -> {
                if (call.streaming()) {
                    snapshot.forEach(output);
                }
                return response;
            });
            return this;
        }

        public Builder respond(Function<Call, ModelResponse> handler) {
            Objects.requireNonNull(handler, "handler");
            steps.add((call, output) -> {
                var response = Objects.requireNonNull(handler.apply(call), "scripted response");
                if (call.streaming()) {
                    emit(response, output);
                }
                return response;
            });
            return this;
        }

        /** Fail after an optional streaming prefix. Sync calls fail without delivering the prefix. */
        public Builder fail(Supplier<? extends RuntimeException> failure, ModelDelta... prefix) {
            Objects.requireNonNull(failure, "failure");
            var snapshot = List.of(prefix);
            steps.add((call, output) -> {
                if (call.streaming()) {
                    snapshot.forEach(output);
                }
                call.request().throwIfCancelled();
                throw Objects.requireNonNull(failure.get(), "scripted exception");
            });
            return this;
        }

        public ScriptedChatModel build() {
            return new ScriptedChatModel(config, steps);
        }
    }
}
