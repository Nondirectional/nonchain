package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Map;
import java.util.Optional;

/**
 * One pending business action, for the trusted approval channel only. The model provides the call ID
 * and arguments. The runtime supplies the session, run and original position. Treat business data as
 * untrusted and render it safely. Retaining this snapshot does not retain the running tool or resources.
 */
public final class ApprovalRequest {
    private final RunId runId;
    private final SessionKey session;
    private final Optional<ChildLink> origin;
    private final int step;
    private final int position;
    private final String toolName;
    private final Optional<String> target;
    private final String callId;
    private final Map<String, Object> rawArguments;
    private final Map<String, Object> arguments;
    private final ApprovalDecision approval = new ApprovalDecision();
    private final ApprovalDecision rejection = new ApprovalDecision();

    ApprovalRequest(int step, int position, ToolAccess raw, ToolAccess effective) {
        var context = effective.context();
        runId = context.runId();
        session = context.session();
        origin = context.origin();
        this.step = step;
        this.position = position;
        toolName = effective.toolName();
        target = effective.target();
        callId = effective.callId().orElseThrow();
        rawArguments = raw.arguments();
        arguments = effective.arguments();
    }

    public RunId runId() {
        return runId;
    }

    public SessionKey session() {
        return session;
    }

    public Optional<ChildLink> origin() {
        return origin;
    }

    public int step() {
        return step;
    }

    public int position() {
        return position;
    }

    public String toolName() {
        return toolName;
    }

    public Optional<String> target() {
        return target;
    }

    public String callId() {
        return callId;
    }

    /** Immutable business fields submitted for authorization, before binding. */
    public Map<String, Object> rawArguments() {
        return rawArguments;
    }

    /** Immutable projection of the bound input, including constructor normalization. */
    public Map<String, Object> arguments() {
        return arguments;
    }

    /** Only completing this request's stage delivers the decision. */
    public ApprovalDecision approve() {
        return approval;
    }

    public ApprovalDecision reject() {
        return rejection;
    }

    @Override
    public String toString() {
        return "ApprovalRequest[redacted]";
    }
}
