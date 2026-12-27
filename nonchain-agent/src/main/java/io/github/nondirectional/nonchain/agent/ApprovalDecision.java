package io.github.nondirectional.nonchain.agent;

/**
 * Opaque decision for a single pending action. Complete the host's stage with the value returned by
 * {@link ApprovalRequest#approve()} or {@link ApprovalRequest#reject()} on that exact request.
 */
public final class ApprovalDecision {
    ApprovalDecision() {}

    @Override
    public String toString() {
        return "ApprovalDecision[redacted]";
    }
}
