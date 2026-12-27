package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.TokenUsage;

import java.util.Optional;
import java.util.function.Supplier;

/** One private, non-recursive summary attempt with no tools, streaming callbacks or independent run. */
final class SummaryCall {
    private boolean called;
    private Optional<TokenUsage> usage = Optional.empty();

    boolean called() {
        return called;
    }

    Optional<TokenUsage> usage() {
        return usage;
    }

    ConversationSummary attempt(Run run, SummaryInput input, TokenBudget mainBudget,
                                RequestPlanner.PrimaryChecks checks) {
        var model = run.compactor.summarizer;
        var budget = run.compactor.summaryBudget == null ? mainBudget : run.compactor.summaryBudget;
        var limits = limits(model, budget);
        if (limits == null) {
            return null;
        }
        var bound = safely(() -> limits.resolve(ModelRequest.builder().privateContext(true)
                .cancellation(run.workerCancellation).messages(input.prompt())
                .maxOutputTokens(limits.window().maxOutputTokens()).build(), false));
        if (bound == null || !current(model, budget, limits, bound, checks)) {
            return null;
        }
        var prepared = safely(() -> model.prepare(bound));
        if (!bound.equals(prepared) || prepared.cancellation() != bound.cancellation()
                || !current(model, budget, limits, prepared, checks)) {
            return null;
        }
        var estimate = safely(() -> budget.measure(run.state.completedSteps() + 1, limits.window(), model,
                limits.config(), prepared, false));
        if (estimate == null || !estimate.fits() || !current(model, budget, limits, prepared, checks)) {
            return null;
        }
        called = true;
        var response = safely(() -> model.generate(prepared));
        if (response != null) {
            usage = response.usage();
        }
        run.state.recordSummary(usage);
        if (response == null || response.stopReason() != StopReason.STOP || response.text().isBlank()
                || response.text().length() > StoredJson.MAX_STRING_LENGTH) {
            return null;
        }
        return input.updated(response.text());
    }

    private static RequestPlanner.Limits limits(ChatModel model, TokenBudget budget) {
        return safely(() -> RequestPlanner.Limits.of(model.config(), model.capabilities(), budget));
    }

    private static boolean current(ChatModel model, TokenBudget budget, RequestPlanner.Limits original,
                                   ModelRequest request, RequestPlanner.PrimaryChecks checks) {
        request.throwIfCancelled();
        if (!original.equals(limits(model, budget))) {
            return false;
        }
        // Primary configuration and authorization queries may block. Read the receiving model last,
        // then recheck only the grants so that no unrelated model lookup can stale its private window.
        checks.validate();
        if (!original.equals(limits(model, budget))) {
            return false;
        }
        checks.authorize();
        request.throwIfCancelled();
        return true;
    }

    /** Isolate summary failures only. Primary authorization and cancellation must still reach the driver. */
    @SuppressWarnings("removal")
    private static <T> T safely(Supplier<T> call) {
        try {
            return call.get();
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return null;
        }
    }
}
