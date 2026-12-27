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
    private final ApprovalHandler approvals;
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
        this(policy, onAttempt, before, after, parallelism, effectRecorder, null);
    }

    ToolExecutor(ToolAuthorization policy, Consumer<ToolAccess> onAttempt, List<Predicate<ToolAccess>> before,
                 List<BiFunction<ToolAccess, ToolResult.Executed, ToolResult.Executed>> after, int parallelism,
                 ToolEffectRecorder effectRecorder, ApprovalHandler approvals) {
        this.approvals = approvals;
        this.parallelism = parallelism;
        this.effectRecorder = effectRecorder;
        this.policy = policy;
        this.onAttempt = onAttempt;
        this.before = List.copyOf(before);
        this.after = List.copyOf(after);
    }

    ToolAuthorization restrictedTo(ChildTask task) {
        return access -> task.checkWorker() == null && policy.allows(access)
                && task.target.authorization.allows(access) && policy.allows(access) && task.checkWorker() == null;
    }

    ToolExecutor forChild(Delegation target, ToolAuthorization narrowed) {
        return new ToolExecutor(narrowed, ignored -> {}, target.before, target.after, parallelism, effectRecorder, approvals);
    }

    ToolResult checkDelegation(Run run, ToolAccess raw, ToolAccess effective, ChildLink link) {
        var stopped = checkCandidateAndCall(run, raw, effective);
        return stopped == null ? check(run, raw.forChild(link.runId()), effective.forChild(link.runId())) : stopped;
    }

    /** ChildTask checks immediately before the action or claim. Recheck after every host transformation. */
    @SuppressWarnings("removal")
    ToolResult publishChild(Supplier<ToolResult> checkAccess, Run parent, ToolAccess access, String output) {
        ToolResult.Executed result = new ToolResult.Success(output);
        for (var transform : after) {
            try {
                result = Objects.requireNonNull(transform.apply(access, result));
            } catch (CancellationException cancelled) {
                return callbackCancellation(parent);
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable failure) {
                return new ToolResult.Failed();
            }
            var stopped = checkAccess.get();
            if (stopped != null) {
                return stopped;
            }
        }
        return result;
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
        boolean delegate = tool == run.spec.delegations().delegate();
        boolean refreshCandidate = delegate || tool.requiresApproval();
        boolean control = DelegationCatalog.CONTROLS.contains(tool);
        var child = control ? run.children.find(fields.get("runId")) : null;
        if (control) {
            if (child == null || !entry.targets().contains(child.target.name())) {
                return new Stop(ChildTask.MISSING);
            }
            target = child.target.name();
        } else if (selection != null) {
            if (!(fields.get(selection.field()) instanceof String name) || !entry.targets().contains(name)) {
                return new Stop(INVALID_TARGET);
            }
            target = name;
        }

        var raw = access(context, call, target, fields, child);
        var stopped = checkPreparation(run, refreshCandidate, child, raw, raw);
        if (stopped != null) {
            return new Stop(stopped);
        }
        var bound = tool.bind(parsed);
        if (selection != null && !target.equals(bound.values().get(selection.field()))) {
            return new Stop(INVALID_TARGET);
        }
        var effective = access(context, call, target, bound.values(), child);
        Supplier<ToolResult> checkAccess = () -> checkPreparation(run, refreshCandidate, child, raw, effective);
        stopped = checkAccess.get();
        if (stopped != null) {
            return new Stop(stopped);
        }
        try {
            onAttempt.accept(effective);
            stopped = checkAccess.get();
            if (stopped != null) {
                return new Stop(stopped);
            }
            for (var guard : before) {
                if (!guard.test(effective)) {
                    return new Stop(new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED));
                }
                stopped = checkAccess.get();
                if (stopped != null) {
                    return new Stop(stopped);
                }
            }
        } catch (CancellationException cancelled) {
            return new Stop(callbackCancellation(run));
        }
        if (child != null) {
            return (Action) () -> child.handleControl(step, raw, effective);
        }
        if (delegate) {
            return (Action) () -> run.children.submit(step, position, this, raw, effective);
        }
        Supplier<ToolResult> checkStart = tool.requiresApproval()
                ? () -> checkSensitive(run, raw, effective, bound) : checkAccess;
        if (tool.requiresApproval()) {
            stopped = checkStart.get();
            if (stopped == null) {
                stopped = ToolApprovals.await(run, approvals, new ApprovalRequest(step, position, raw, effective));
            }
            if (stopped == null) {
                stopped = checkStart.get();
            }
            if (stopped != null) {
                return new Stop(stopped);
            }
        }
        return (Action) () -> execute(run, raw, effective, bound, pending, checkStart);
    }

    private ToolResult checkPreparation(Run run, boolean refreshCandidate, ChildTask child,
                                        ToolAccess raw, ToolAccess bound) {
        if (child != null) {
            return child.checkControl(raw, bound);
        }
        if (refreshCandidate) {
            // A candidate can disappear during generation or in an earlier preparation callback.
            return checkCandidateAndCall(run, raw, bound);
        }
        return check(run, raw, bound);
    }

    private static ToolAccess access(ToolContext context, ToolCall call, String target,
                                     java.util.Map<String, Object> fields, ChildTask child) {
        var access = new ToolAccess(context, call.name(), target, call.id(), fields);
        return child == null ? access : access.forChild(child.link.runId());
    }

    private ToolResult checkSensitive(Run run, ToolAccess raw, ToolAccess effective, Tool.Bound bound) {
        try {
            // Accessors and either grant lookup can block. End with the actual operation's authorization.
            run.requireDelegation();
            var stopped = checkCandidateAndCall(run, raw, effective);
            if (stopped != null) {
                return stopped;
            }
            if (!ToolApprovals.unchanged(bound)) {
                return ToolApprovals.REFUSED;
            }
            run.requireDelegation();
            stopped = checkCandidateAndCall(run, raw, effective);
            return stopped == null ? ToolApprovals.stopped(run) : stopped;
        } catch (ChildTask.Refused denied) {
            return ToolApprovals.REFUSED;
        } catch (CancellationException cancelled) {
            return callbackCancellation(run);
        }
    }

    private ToolResult execute(Run run, ToolAccess raw, ToolAccess effective, Tool.Bound bound,
                               ToolEffect pending, Supplier<ToolResult> checkStart) {
        // ToolStarted listeners may have revoked access or cancelled the run.
        var stopped = checkStart.get();
        if (stopped != null) {
            return stopped;
        }
        if (pending != null) {
            if (!run.state.effects.begin(run, effectRecorder, pending)) {
                return new ToolResult.Failed();
            }
            // The host's durable write may block, cancel the run or change permissions.
            stopped = checkStart.get();
            if (stopped != null) {
                run.state.effects.finish(run, effectRecorder, pending, ToolEffect.Status.NOT_STARTED);
                return stopped;
            }
        }
        // Ordinary handlers can read private records. Only effectful ones receive an operation key.
        var personal = new ToolContext.PersonalAccess(() -> checkCandidateAndCall(run, raw, effective));
        var outcome = invoke(run, raw, effective, bound, pending, personal);
        if (!(outcome instanceof ToolResult.Executed result)
                || (pending == null && after.isEmpty() && !personal.requested())) {
            return outcome;
        }
        // With transformations pending, never publish the unprocessed or partially redacted content.
        for (var transform : after) {
            stopped = checkPublication(run, raw, effective, personal);
            if (stopped != null) {
                return stopped;
            }
            try {
                result = Objects.requireNonNull(transform.apply(effective, result));
            } catch (CancellationException cancelled) {
                return callbackCancellation(run);
            }
        }
        stopped = checkPublication(run, raw, effective, personal);
        return stopped == null ? result : stopped;
    }

    private static ToolResult callbackCancellation(Run run) {
        // An interceptor can observe a cancelled dependency without the host cancelling this run.
        return run.observeCancellation() ? new ToolResult.Cancelled() : new ToolResult.Failed();
    }

    @SuppressWarnings("removal")
    private ToolResult invoke(Run run, ToolAccess raw, ToolAccess effective, Tool.Bound bound,
                              ToolEffect pending, ToolContext.PersonalAccess personal) {
        Supplier<ToolResult> format;
        try (personal) {
            format = bound.action().call(new ToolContext(run, pending, personal));
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            if (pending != null) {
                run.state.effects.finish(run, effectRecorder, pending, ToolEffect.Status.UNKNOWN);
                return new ToolResult.Failed();
            }
            if (personal.stopped() != null) {
                return resolveRefusal(run, personal.stopped());
            }
            if (failure instanceof CancellationException cancelled) {
                throw cancelled;
            }
            return new ToolResult.Failed();
        }
        var refusal = personal.stopped();
        if (pending != null && !run.state.effects.finish(run, effectRecorder, pending, ToolEffect.Status.RETURNED)) {
            return new ToolResult.Failed();
        }
        if (refusal != null) {
            return resolveRefusal(run, refusal);
        }
        if (pending != null || personal.requested()) {
            // The handler or recorder can revoke access. Guard formatting and publication separately.
            var stopped = checkPublication(run, raw, effective, personal);
            if (stopped != null) {
                return stopped;
            }
        }
        try {
            return format.get();
        } catch (VirtualMachineError | ThreadDeath | CancellationException stop) {
            throw stop;
        } catch (Throwable failure) {
            return new ToolResult.Failed();
        }
    }

    private static ToolResult resolveRefusal(Run run, ToolResult refusal) {
        var stopped = ToolDispatcher.stopped(run);
        return stopped == null ? refusal : stopped;
    }

    private ToolResult checkPublication(Run run, ToolAccess raw, ToolAccess effective,
                                        ToolContext.PersonalAccess personal) {
        return personal.requested() ? checkCandidateAndCall(run, raw, effective) : check(run, raw, effective);
    }

    ToolResult checkCandidateAndCall(Run run, ToolAccess raw, ToolAccess effective) {
        // A worker may be checking a parent's grant. Discovery keeps its owner, never an operation key.
        var context = raw.context().idempotencyKey().isEmpty() ? raw.context() : new ToolContext(run);
        var candidate = new ToolAccess(context, raw.toolName(), raw.target().orElse(null), null, java.util.Map.of());
        var discovery = check(run, candidate);
        if (discovery instanceof ToolResult.Denied) {
            return UNAVAILABLE;
        }
        return discovery == null ? check(run, raw, effective) : discovery;
    }

    private ToolResult check(Run run, ToolAccess raw, ToolAccess effective) {
        var stopped = check(run, raw);
        // Map equality ignores iteration order. A record constructor can reorder routes without changing keys.
        return stopped != null || raw == effective ? stopped : check(run, effective);
    }

    private ToolResult check(Run run, ToolAccess access) {
        return ToolDiscovery.checkCurrent(run, policy, access);
    }
}
