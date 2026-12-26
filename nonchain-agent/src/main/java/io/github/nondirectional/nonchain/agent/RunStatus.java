package io.github.nondirectional.nonchain.agent;

/** Lifecycle states visible to the host. Only terminal states can appear in a RunResult. */
public enum RunStatus {
    PENDING, RUNNING, WAITING_APPROVAL,
    COMPLETED, CANCELLED, FAILED, STEP_LIMIT_REACHED, BUDGET_EXCEEDED;

    public boolean terminal() {
        return switch (this) {
            case PENDING, RUNNING, WAITING_APPROVAL -> false;
            case COMPLETED, CANCELLED, FAILED, STEP_LIMIT_REACHED, BUDGET_EXCEEDED -> true;
        };
    }
}
