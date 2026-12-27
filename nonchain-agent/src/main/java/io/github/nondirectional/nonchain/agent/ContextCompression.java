package io.github.nondirectional.nonchain.agent;

import java.util.concurrent.CancellationException;
import java.util.function.Function;

/** A single over-budget step. Only the winning selection is reused on subsequent steps. */
final class ContextCompression {
    private final Run run;
    private final ContextCompactor policy;
    private final int historyEnd;
    private ContextSelection selection;
    private RequestPlanner.Measurement measurement;
    private final SummaryCall summary = new SummaryCall();
    private RunEvent.CompactionOutcome outcome = RunEvent.CompactionOutcome.ERROR;
    private int passes;

    ContextCompression(Run run, RequestPlanner.Measurement initial) {
        this.run = run;
        policy = run.compactor;
        historyEnd = SummaryInput.olderTurns(run.session.transcript().entries(), policy.recentTurns);
        selection = run.selection;
        measurement = initial;
    }

    RequestPlanner.Prepared reduce(TokenBudget budget,
                                   Function<ContextSelection, RequestPlanner.Measurement> measure,
                                   RequestPlanner.PrimaryChecks checks) {
        int step = measurement.estimate().step();
        long before = measurement.estimate().inputTokens();
        long start = System.nanoTime();
        try (var span = run.recorder.compaction(step)) {
            run.emit(new RunEvent.CompactionStarted(run.id, step, before));
            try {
                checks.validate();
                trimReferences(measure);
                if (needsReduction()) {
                    shortenResults(measure);
                }
                if (needsReduction()) {
                    summarize(budget, measure, checks);
                }
                if (!measurement.estimate().fits()) {
                    if (outcome != RunEvent.CompactionOutcome.SUMMARY_FAILED) {
                        outcome = RunEvent.CompactionOutcome.EXHAUSTED;
                    }
                    throw new TokenBudget.Stop();
                }
                outcome = RunEvent.CompactionOutcome.APPLIED;
            } catch (CancellationException cancelled) {
                if (run.signalFailure() == null) {
                    run.control.cancel();
                    outcome = RunEvent.CompactionOutcome.CANCELLED;
                }
                throw cancelled;
            } finally {
                var done = new RunEvent.CompactionFinished(run.id, step, outcome, passes,
                        measurement.estimate().inputTokens(), summary.called(), summary.usage(), System.nanoTime() - start);
                span.compaction(before, done);
                run.emit(done);
            }
        }
        run.selection = selection;
        return measurement.prepared();
    }

    private void summarize(TokenBudget budget, Function<ContextSelection, RequestPlanner.Measurement> measure,
                           RequestPlanner.PrimaryChecks checks) {
        var input = SummaryInput.collect(run, historyEnd, selection.summary());
        // Leave one invocation for the primary request.
        if (!input.canReduce() || run.request.modelCallBudget() - run.state.modelCalls() < 2) {
            return;
        }
        passes++;
        var next = summary.attempt(run, input, budget, checks);
        run.workerCancellation.throwIfCancelled();
        checks.validate();
        if (next == null) {
            outcome = RunEvent.CompactionOutcome.SUMMARY_FAILED;
            return;
        }
        var candidate = selection.summarized(next);
        var reduced = measure.apply(candidate);
        if (reduced.estimate().inputTokens() < measurement.estimate().inputTokens()) {
            selection = candidate;
            measurement = reduced;
        }
    }

    private boolean needsReduction() {
        return !measurement.estimate().fits() && passes < policy.maxPasses;
    }

    private void trimReferences(Function<ContextSelection, RequestPlanner.Measurement> measure) {
        int count = Math.min(run.context.referenceData().size(), selection.references());
        // Use batches for a large retrieval set, reserving space for the other two strategies.
        int batch = Math.ceilDiv(count, Math.max(1, policy.maxPasses - 2));
        while (count > 0 && needsReduction()) {
            count = Math.max(0, count - batch);
            apply(selection.retain(count), measure);
        }
    }

    private void shortenResults(Function<ContextSelection, RequestPlanner.Measurement> measure) {
        var history = run.session.transcript().entries();
        var current = run.state.messages();
        var next = selection.abbreviate(historyEnd, current.size(), policy.toolExcerpt);
        if (!next.current(current).equals(selection.current(current))
                || !next.history(history).equals(selection.history(history))) {
            apply(next, measure);
        }
    }

    private void apply(ContextSelection next, Function<ContextSelection, RequestPlanner.Measurement> measure) {
        passes++;
        measurement = measure.apply(next);
        selection = next;
    }
}
