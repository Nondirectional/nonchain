package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Map;
import java.util.Optional;

/** Trusted host view of one candidate or action. Only context() establishes the caller's identity. */
public final class ToolAccess {
    private final ToolContext context;
    private final String toolName;
    private final String target;
    private final String callId;
    private final RunId childRunId;
    private final Map<String, Object> arguments;

    ToolAccess(ToolContext context, String toolName, String target, String callId, Map<String, Object> arguments) {
        this(context, toolName, target, callId, arguments, null);
    }

    private ToolAccess(ToolContext context, String toolName, String target, String callId,
                       Map<String, Object> arguments, RunId childRunId) {
        this.childRunId = childRunId;
        this.context = context;
        this.toolName = toolName;
        this.target = target;
        this.callId = callId;
        this.arguments = arguments;
    }

    ToolAccess inContext(ToolContext scope) {
        return scope == context ? this : new ToolAccess(scope, toolName, target, callId, arguments, childRunId);
    }

    ToolAccess forChild(RunId id) {
        return new ToolAccess(context, toolName, target, callId, arguments, id);
    }

    /** Present when authorizing a concrete child record owned by this run. */
    public Optional<RunId> childRunId() {
        return Optional.ofNullable(childRunId);
    }

    public ToolContext context() {
        return context;
    }

    public String toolName() {
        return toolName;
    }

    /** Present for a specific candidate both at discovery and at execution. */
    public Optional<String> target() {
        return Optional.ofNullable(target);
    }

    /** An untrusted model identifier, absent at discovery. */
    public Optional<String> callId() {
        return Optional.ofNullable(callId);
    }

    public boolean discovery() {
        return callId == null;
    }

    /** Immutable JSON values. Empty at discovery. Never use model arguments as host credentials. */
    public Map<String, Object> arguments() {
        return arguments;
    }

    @Override
    public String toString() {
        return "ToolAccess[redacted]";
    }
}
