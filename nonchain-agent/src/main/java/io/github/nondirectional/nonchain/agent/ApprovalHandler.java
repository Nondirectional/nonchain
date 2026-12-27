package io.github.nondirectional.nonchain.agent;

import java.util.concurrent.CompletionStage;

/**
 * A trusted host channel. Authenticate the approver and return promptly, completing each stage
 * independently of the run's executor. Calls can overlap. The host owns expiry and cleanup.
 */
@FunctionalInterface
public interface ApprovalHandler {
    CompletionStage<ApprovalDecision> request(ApprovalRequest request);
}
