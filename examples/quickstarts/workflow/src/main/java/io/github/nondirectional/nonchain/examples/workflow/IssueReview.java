package io.github.nondirectional.nonchain.examples.workflow;

import io.github.nondirectional.nonchain.workflow.Workflow;
import io.github.nondirectional.nonchain.workflow.WorkflowResult;

import java.util.List;

public final class IssueReview {
    private IssueReview() {}

    record Review(int openIssues, String status) {}

    static WorkflowResult<Review> run(int issues, int limit) {
        var flow = Workflow.<Review>builder().name("release").startAt("check").maxSteps(limit)
                .step("check", state -> {
                    if (state.openIssues() < 0) throw new IllegalArgumentException("问题数为负");
                    return state;
                })
                .route("check", state -> state.openIssues() == 0 ? "ready" : "hold")
                .step("ready", state -> new Review(0, "可发布")).end("ready")
                .step("hold", state -> new Review(state.openIssues(), "待修复")).end("hold")
                .build();
        return flow.run(new Review(issues, "待检查"));
    }

    public static void main(String[] args) {
        for (var result : List.of(run(2, 2), run(0, 2), run(-1, 2), run(2, 1))) {
            System.out.println(result.runId() + " " + result.executedNodes() + " "
                    + result.failure().map(f -> f.node() + " " + f.code()).orElse(result.state().status()));
        }
    }
}
