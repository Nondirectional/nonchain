package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolCall;

import java.util.function.Consumer;

/** Join a step's discovery grant with the current host policy immediately before each effect. */
final class ToolExecutor implements ToolDispatcher {
    private static final ToolResult.Denied INVALID_TARGET =
            new ToolResult.Denied(ToolResult.DenialCode.TOOL_TARGET_NOT_ALLOWED);
    private final ToolAuthorization policy;
    private final Consumer<ToolAccess> onAttempt;

    ToolExecutor(ToolAuthorization policy, Consumer<ToolAccess> onAttempt) {
        this.policy = policy;
        this.onAttempt = onAttempt;
    }

    @Override
    public Snapshot discover(Run run) {
        var discovery = ToolDiscovery.collect(run, policy);
        return new Snapshot(discovery.schemas(), (owner, call) -> owner == run
                ? prepare(run, call, discovery.entries().get(call.name())) : new Stop(UNAVAILABLE));
    }

    private Prepared prepare(Run run, ToolCall call, ToolDiscovery.Entry entry) {
        var context = new ToolContext(run);
        var tool = entry.tool();
        var parsed = tool.arguments(call.arguments());
        var fields = parsed.values();
        var selection = tool.targets();
        String target = null;
        if (selection != null) {
            if (!(fields.get(selection.field()) instanceof String name) || !entry.targets().contains(name)) {
                return new Stop(INVALID_TARGET);
            }
            target = name;
        }

        var raw = new ToolAccess(context, call.name(), target, call.id(), fields);
        var stopped = check(run, raw);
        if (stopped != null) {
            return new Stop(stopped);
        }
        var bound = tool.bind(context, parsed);
        if (selection != null && !target.equals(bound.values().get(selection.field()))) {
            return new Stop(INVALID_TARGET);
        }
        var effective = new ToolAccess(context, call.name(), target, call.id(), bound.values());
        stopped = check(run, raw, effective);
        if (stopped != null) {
            return new Stop(stopped);
        }
        onAttempt.accept(effective);
        stopped = check(run, raw, effective);
        if (stopped != null) {
            return new Stop(stopped);
        }
        return (Action) () -> {
            // ToolStarted listeners may have revoked access or cancelled the run.
            var denied = check(run, raw, effective);
            return denied != null ? denied : new ToolResult.Success(bound.action().call());
        };
    }

    private ToolResult check(Run run, ToolAccess raw, ToolAccess effective) {
        var stopped = check(run, raw);
        // Map equality ignores iteration order. A record constructor can reorder routes without changing keys.
        return stopped != null ? stopped : check(run, effective);
    }

    private ToolResult check(Run run, ToolAccess access) {
        var stopped = ToolDispatcher.stopped(run);
        if (stopped != null) {
            return stopped;
        }
        var denied = ToolDiscovery.check(policy, access);
        return denied != null ? denied : ToolDispatcher.stopped(run);
    }
}
