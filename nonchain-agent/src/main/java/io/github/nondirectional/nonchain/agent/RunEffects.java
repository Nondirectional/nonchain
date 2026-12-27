package io.github.nondirectional.nonchain.agent;

import java.util.List;
import java.util.concurrent.ConcurrentSkipListMap;

/** Keep facts about handler invocation separate from tool output and session commits. */
final class RunEffects {
    private final ConcurrentSkipListMap<Long, ToolEffect> operations = new ConcurrentSkipListMap<>();
    private volatile boolean recordError;
    private volatile boolean unknown;

    boolean begin(Run run, ToolEffectRecorder recorder, ToolEffect pending) {
        if (operations.putIfAbsent(pending.index(), pending) != null) {
            stop(run);
            return false;
        }
        if (record(run, recorder, pending)) {
            return true;
        }
        operations.put(pending.index(), pending.withStatus(ToolEffect.Status.NOT_STARTED));
        return false;
    }

    boolean finish(Run run, ToolEffectRecorder recorder, ToolEffect pending, ToolEffect.Status status) {
        var outcome = pending.withStatus(status);
        operations.put(pending.index(), outcome);
        if (status == ToolEffect.Status.UNKNOWN) {
            // Stop peers before either host callback can block.
            stopTree(run, false);
        }
        run.observeCancellation();
        return record(run, recorder, outcome);
    }

    @SuppressWarnings("removal")
    private boolean record(Run run, ToolEffectRecorder recorder, ToolEffect effect) {
        try {
            recorder.record(run.session.key(), effect);
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            stop(run);
            run.observeCancellation();
            return false;
        }
        run.observeCancellation();
        return true;
    }

    private void stop(Run run) {
        stopTree(run, true);
    }

    void stopTree(Run run, boolean recording) {
        if (recording) {
            recordError = true;
        } else {
            unknown = true;
        }
        run.control.failWorkers();
        if (run.origin != null) {
            run.origin.stopEffects(recording);
        }
    }

    RunFailure failure() {
        if (recordError) {
            return RunFailure.EFFECT_RECORD_ERROR;
        }
        return unknown ? RunFailure.TOOL_OUTCOME_UNKNOWN : null;
    }

    List<ToolEffect> snapshot() {
        // A worker that died before its terminal update leaves an uncertain operation.
        return operations.values().stream().map(effect -> effect.status() == ToolEffect.Status.PENDING
                ? effect.withStatus(ToolEffect.Status.UNKNOWN) : effect).toList();
    }
}
