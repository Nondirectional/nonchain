package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ChatModel;

import java.util.Objects;

/**
 * Immutable, opt-in policy for over-budget requests. The host entrusts the summary model with
 * private history and completed tool groups. All selections and summaries belong to one run.
 */
public final class ContextCompactor {
    final ChatModel summarizer;
    final TokenBudget summaryBudget;
    final int recentTurns;
    final int toolExcerpt;
    final int maxPasses;

    private ContextCompactor(ChatModel summarizer, TokenBudget budget, int recentTurns, int excerpt, int maxPasses) {
        this.summarizer = Objects.requireNonNull(summarizer, "summarizer");
        if (recentTurns < 0 || excerpt < 2 || maxPasses < 1) {
            throw new IllegalArgumentException("Invalid context compression policy");
        }
        summaryBudget = budget;
        this.recentTurns = recentTurns;
        toolExcerpt = excerpt;
        this.maxPasses = maxPasses;
    }

    /** Use the runtime's estimator and reservation with the summary model's own window and output limits. */
    public static ContextCompactor incremental(ChatModel summarizer) {
        return new ContextCompactor(summarizer, null, 2, 2048, 8);
    }

    /** Select a separate estimator and output reservation for a different summary model. */
    public static ContextCompactor incremental(ChatModel summarizer, TokenBudget budget) {
        return new ContextCompactor(summarizer, Objects.requireNonNull(budget, "summary budget"), 2, 2048, 8);
    }

    /** Keep at least this many completed historical turns verbatim. Defaults to two. */
    public ContextCompactor keepRecentTurns(int turns) {
        return new ContextCompactor(summarizer, summaryBudget, turns, toolExcerpt, maxPasses);
    }

    /** Combined number of Unicode code points to retain from the beginning and end, excluding the marker. */
    public ContextCompactor toolExcerpt(int codePoints) {
        return new ContextCompactor(summarizer, summaryBudget, recentTurns, codePoints, maxPasses);
    }

    /** Bound the number of reductions per main request, including at most one summary attempt. */
    public ContextCompactor maxPasses(int limit) {
        return new ContextCompactor(summarizer, summaryBudget, recentTurns, toolExcerpt, limit);
    }
}
