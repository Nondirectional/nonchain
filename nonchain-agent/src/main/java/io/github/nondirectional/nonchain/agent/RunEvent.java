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

    record ModelStarted(RunId runId, int number) implements RunEvent {
        public ModelStarted {
            checkStep(runId, number);
        }
    }

    record ModelFinished(RunId runId, int number, StopReason reason) implements RunEvent {
        public ModelFinished {
            checkStep(runId, number);
            Objects.requireNonNull(reason, "reason");
        }
    }

    record ModelFailed(RunId runId, int number, boolean cancelled) implements RunEvent {
        public ModelFailed {
            checkStep(runId, number);
        }
    }

    /** Positions follow the model's original order, starting at one. No model-supplied identifiers. */
    record ToolStarted(RunId runId, int number, int position) implements RunEvent {
        public ToolStarted {
            checkAction(runId, number, position);
        }
    }

    /** A denial may precede execution and therefore have no ToolStarted or ToolFinished event. */
    record ToolDenied(RunId runId, int number, int position, ToolResult.DenialCode code) implements RunEvent {
        public ToolDenied {
            checkAction(runId, number, position);
            Objects.requireNonNull(code, "code");
        }
    }

    /** A trusted instruction was loaded at this call position. No body, name or model-supplied ID. */
    record SkillActivated(RunId runId, int number, int position) implements RunEvent {
        public SkillActivated {
            checkAction(runId, number, position);
        }
    }

    enum ToolOutcome {
        SUCCEEDED, DENIED, FAILED, CANCELLED
    }

    record ToolFinished(RunId runId, int number, int position, ToolOutcome outcome) implements RunEvent {
        public ToolFinished {
            checkAction(runId, number, position);
            Objects.requireNonNull(outcome, "outcome");
        }
    }

    private static void checkAction(RunId runId, int number, int position) {
        checkStep(runId, number);
        if (position < 1) {
            throw new IllegalArgumentException("Tool positions start at one");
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
