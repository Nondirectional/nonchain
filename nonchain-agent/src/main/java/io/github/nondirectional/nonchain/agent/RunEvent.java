package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.StopReason;

import java.util.Objects;

/** Progress for one authorized subscription. Text and diagnostics use separate channels. */
public sealed interface RunEvent {
    RunId runId();

    record Started(RunId runId) implements RunEvent {
        public Started {
            Objects.requireNonNull(runId, "runId");
        }
    }

    record StepStarted(RunId runId, int number) implements RunEvent {
        public StepStarted {
            checkStep(runId, number);
        }
    }

    record StepFinished(RunId runId, int number, StopReason reason) implements RunEvent {
        public StepFinished {
            checkStep(runId, number);
            Objects.requireNonNull(reason, "reason");
        }
    }

    record Terminal(RunId runId, RunStatus status, int completedSteps) implements RunEvent {
        public Terminal {
            Objects.requireNonNull(runId, "runId");
            if (!status.terminal() || completedSteps < 0) {
                throw new IllegalArgumentException("Invalid terminal event");
            }
        }
    }

    private static void checkStep(RunId runId, int number) {
        Objects.requireNonNull(runId, "runId");
        if (number < 1) {
            throw new IllegalArgumentException("Step numbers start at one");
        }
    }
}
