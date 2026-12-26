package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolCall;

import java.util.List;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.function.Supplier;

/** Join a step's discovery grant with the current host policy immediately before each effect. */
final class ToolExecutor implements ToolDispatcher {
    private static final ToolResult.Denied INVALID_TARGET =
            new ToolResult.Denied(ToolResult.DenialCode.TOOL_TARGET_NOT_ALLOWED);
    private final int parallelism;
    private final ToolEffectRecorder effectRecorder;
    private final ToolAuthorization policy;
    private final Consumer<ToolAccess> onAttempt;
    private final List<Predicate<ToolAccess>> before;
    private final List<BiFunction<ToolAccess, ToolResult.Executed, ToolResult.Executed>> after;

    ToolExecutor(ToolAuthorization policy, Consumer<ToolAccess> onAttempt, List<Predicate<ToolAccess>> before,
                 List<BiFunction<ToolAccess, ToolResult.Executed, ToolResult.Executed>> after, int parallelism) {
        this(policy, onAttempt, before, after, parallelism, (owner, effect) -> {});
    }

    ToolExecutor(ToolAuthorization policy, Consumer<ToolAccess> onAttempt, List<Predicate<ToolAccess>> before,
                 List<BiFunction<ToolAccess, ToolResult.Executed, ToolResult.Executed>> after, int parallelism,
                 ToolEffectRecorder effectRecorder) {
        this.parallelism = parallelism;
        this.effectRecorder = effectRecorder;
        this.policy = policy;
        this.onAttempt = onAttempt;
        this.before = List.copyOf(before);
        this.after = List.copyOf(after);
    }

    @Override
    public Snapshot discover(Run run) {
        var discovery = ToolDiscovery.collect(run, policy);
        return new Snapshot(discovery.schemas(), (owner, step, position, call) -> {
            if (owner != run) {
                return new Stop(UNAVAILABLE);
            }
            var skill = discovery.skills().get(call.name());
            return skill == null ? prepare(run, step, position, call, discovery.entries().get(call.name()))
                    : run.skills.activate(run, call, skill, policy);
        }, parallelism);
    }

    private Prepared prepare(Run run, int step, int position, ToolCall call, ToolDiscovery.Entry entry) {
        var tool = entry.tool();
        var pending = tool.hasSideEffects()
                ? new ToolEffect(run.id, step, position, tool.schema().name(), ToolEffect.Status.PENDING) : null;
        var context = new ToolContext(run, pending);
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
        try {
            onAttempt.accept(effective);
            stopped = check(run, raw, effective);
            if (stopped != null) {
                return new Stop(stopped);
            }
            for (var guard : before) {
                if (!guard.test(effective)) {
                    return new Stop(new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED));
                }
                stopped = check(run, raw, effective);
                if (stopped != null) {
                    return new Stop(stopped);
                }
            }
        } catch (CancellationException cancelled) {
            return new Stop(callbackCancellation(run));
        }
        return (Action) () -> execute(run, raw, effective, bound, pending);
    }

    private ToolResult execute(Run run, ToolAccess raw, ToolAccess effective, Tool.Bound bound,
                               ToolEffect pending) {
        // ToolStarted listeners may have revoked access or cancelled the run.
        var stopped = check(run, raw, effective);
        if (stopped != null) {
            return stopped;
        }
        if (pending != null) {
            if (!run.state.effects.begin(run, effectRecorder, pending)) {
                return new ToolResult.Failed();
            }
            // The host's durable write may block, cancel the run or change permissions.
            stopped = check(run, raw, effective);
            if (stopped != null) {
                run.state.effects.finish(run, effectRecorder, pending, ToolEffect.Status.NOT_STARTED);
                return stopped;
            }
        }
        var outcome = invoke(run, raw, effective, bound, pending);
        if (!(outcome instanceof ToolResult.Executed result) || (pending == null && after.isEmpty())) {
            return outcome;
        }
        // With transformations pending, never publish the unprocessed or partially redacted content.
        for (var transform : after) {
            stopped = check(run, raw, effective);
            if (stopped != null) {
                return stopped;
            }
            try {
                result = Objects.requireNonNull(transform.apply(effective, result));
            } catch (CancellationException cancelled) {
                return callbackCancellation(run);
            }
        }
        stopped = check(run, raw, effective);
        return stopped == null ? result : stopped;
    }

    private static ToolResult callbackCancellation(Run run) {
        // An interceptor can observe a cancelled dependency without the host cancelling this run.
        return run.observeCancellation() ? new ToolResult.Cancelled() : new ToolResult.Failed();
    }

    @SuppressWarnings("removal")
    private ToolResult invoke(Run run, ToolAccess raw, ToolAccess effective, Tool.Bound bound,
                              ToolEffect pending) {
        Supplier<String> format;
        try {
            format = bound.action().call();
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            if (pending != null) {
                run.state.effects.finish(run, effectRecorder, pending, ToolEffect.Status.UNKNOWN);
            } else if (failure instanceof CancellationException cancelled) {
                throw cancelled;
            }
            return new ToolResult.Failed();
        }
        if (pending != null) {
            if (!run.state.effects.finish(run, effectRecorder, pending, ToolEffect.Status.RETURNED)) {
                return new ToolResult.Failed();
            }
            // The terminal recorder may revoke access. Guard formatting and subsequent publication separately.
            var stopped = check(run, raw, effective);
            if (stopped != null) {
                return stopped;
            }
        }
        try {
            return new ToolResult.Success(format.get());
        } catch (VirtualMachineError | ThreadDeath | CancellationException stop) {
            throw stop;
        } catch (Throwable failure) {
            return new ToolResult.Failed();
        }
    }

    private ToolResult check(Run run, ToolAccess raw, ToolAccess effective) {
        var stopped = check(run, raw);
        // Map equality ignores iteration order. A record constructor can reorder routes without changing keys.
        return stopped != null ? stopped : check(run, effective);
    }

    private ToolResult check(Run run, ToolAccess access) {
        return ToolDiscovery.checkCurrent(run, policy, access);
    }
}
