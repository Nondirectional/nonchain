package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.RequestTokenEstimator;

import java.util.Objects;
import java.util.OptionalLong;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.MEASURABLE_INPUT;

/** An immutable, opt-in reservation shared by a runtime. All measurements belong to individual runs. */
public final class TokenBudget {
    private final int reserved;
    private final RequestTokenEstimator estimator;

    private TokenBudget(int tokens, RequestTokenEstimator estimator) {
        if (tokens <= 0) {
            throw new IllegalArgumentException("Output reservation must be positive");
        }
        reserved = tokens;
        this.estimator = Objects.requireNonNull(estimator, "estimator");
    }

    /** Reserve the full amount for every call, even if a lower output cap is already configured. */
    public static TokenBudget reserveOutput(int tokens, RequestTokenEstimator estimator) {
        return new TokenBudget(tokens, estimator);
    }

    public int reservedOutputTokens() {
        return reserved;
    }

    record Window(long contextWindow, int maxOutputTokens) {}

    static OptionalLong contextWindow(ModelCapabilities configured, ModelCapabilities published) {
        if (configured.contextWindow().isEmpty() || published.contextWindow().isEmpty()) {
            return OptionalLong.empty();
        }
        return OptionalLong.of(Math.min(configured.contextWindow().getAsLong(), published.contextWindow().getAsLong()));
    }

    Window window(ModelConfig config, ModelCapabilities published, OptionalLong available) {
        var configured = config.capabilities();
        if (!configured.supports(MEASURABLE_INPUT) || !published.supports(MEASURABLE_INPUT)) {
            throw new Stop(RunFailure.MODEL_INPUT_UNMEASURABLE);
        }
        long size = available.orElseThrow(() -> new Stop(RunFailure.CONTEXT_WINDOW_UNAVAILABLE));
        if (reserved >= size) {
            throw new Stop(RunFailure.INVALID_TOKEN_BUDGET);
        }
        int cap = config.maxOutputTokens() == null ? reserved : Math.min(reserved, config.maxOutputTokens());
        cap = Math.min(cap, configured.maxOutputTokens().orElse(cap));
        return new Window(size, Math.min(cap, published.maxOutputTokens().orElse(cap)));
    }

    @SuppressWarnings("removal")
    TokenEstimate measure(int step, Window window, ChatModel model, ModelConfig config,
                          ModelRequest prepared, boolean streaming) {
        prepared.throwIfCancelled();
        long count;
        try {
            count = estimator.estimate(model, config, prepared, streaming);
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            // The cause may contain the entire input. Do not forward it even to a diagnostics listener.
            throw new Stop(RunFailure.TOKEN_ESTIMATE_FAILED);
        }
        prepared.throwIfCancelled();
        if (count < 0) {
            throw new Stop(RunFailure.TOKEN_ESTIMATE_FAILED);
        }
        return new TokenEstimate(step, count, window.contextWindow() - reserved, reserved, window.maxOutputTokens());
    }

    /** Transfer a safe outcome to the run driver, without ever wrapping the estimator exception. */
    static final class Stop extends RuntimeException {
        @java.io.Serial
        private static final long serialVersionUID = 1L;
        private final RunFailure failure;

        Stop(RunFailure failure) {
            super(null, null, false, false);
            this.failure = Objects.requireNonNull(failure);
        }

        Stop() {
            super(null, null, false, false);
            failure = null;
        }

        RunResult finish(Run run) {
            return failure == null ? run.state.finish(run.id, RunStatus.BUDGET_EXCEEDED)
                    : run.state.fail(run.id, failure);
        }
    }
}
