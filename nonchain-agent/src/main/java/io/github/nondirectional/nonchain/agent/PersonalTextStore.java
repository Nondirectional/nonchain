package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.agent.PersonalDataPolicy.Operation;
import io.github.nondirectional.nonchain.agent.VersionedText.Update;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentMap;

/** One instance per namespace. No host callback is invoked while holding a storage lock. */
final class PersonalTextStore {
    private record Owner(RunIdentity identity, String agent) {
        Owner(RunContext context) {
            this(context.identity(), context.session().agentId());
        }
    }

    private final ConcurrentMap<Owner, ConcurrentMap<String, VersionedText>> owners = new ConcurrentHashMap<>();
    private final PersonalDataPolicy policy;

    PersonalTextStore(PersonalDataPolicy policy) {
        this.policy = Objects.requireNonNull(policy, "personal data policy");
    }

    List<String> files(RunContext context) {
        requireReader(context);
        var entries = owners.get(new Owner(context));
        if (entries == null) {
            return List.of();
        }
        var visible = entries.values().stream().filter(entry -> entry.content().isPresent())
                .map(VersionedText::name).sorted()
                // Excluded names are not refusals of the list operation itself.
                .filter(path -> readRefusal(context, Operation.LIST_FILE, path) == null
                        && readRefusal(context, Operation.READ_FILE, path) == null)
                .toList();
        requireReader(context);
        return visible;
    }

    VersionedText read(RunContext context, Operation operation, String name) {
        var decision = readRefusal(context, operation, name);
        if (decision != null) {
            throw denied(context, decision);
        }
        var entries = owners.get(new Owner(context));
        var value = entries == null ? null : entries.get(name);
        return value == null ? VersionedText.missing(context, name) : value;
    }

    Update update(ToolContext context, Operation operation, String name, long expected, Optional<String> text) {
        if (expected < 0) {
            throw new IllegalArgumentException("Negative text version");
        }
        if (!context.canUpdatePersonalData() || !canWrite(context, operation, name)) {
            context.denyPersonalAccess(ToolResult.DenialCode.TOOL_DENIED);
            return Update.DENIED;
        }
        var entries = owners.computeIfAbsent(new Owner(context), ignored -> new ConcurrentHashMap<>());
        var previous = entries.get(name);
        if ((previous == null ? 0 : previous.version()) != expected) {
            // Reporting a version mismatch is also a decision about private state.
            return canWrite(context, operation, name) ? Update.CONFLICT : Update.DENIED;
        }
        var content = text.map(value -> new VersionedText.Content(value, context.session().sessionId(), context.runId()));
        var next = new VersionedText(context.identity(), context.session().agentId(), name,
                Math.incrementExact(expected), content);
        if (!canWrite(context, operation, name)) {
            return Update.DENIED;
        }
        boolean applied = previous == null ? entries.putIfAbsent(name, next) == null
                : entries.replace(name, previous, next);
        return applied ? Update.APPLIED : Update.CONFLICT;
    }

    private static SecurityException denied(RunContext context, ToolResult.DenialCode code) {
        context.denyPersonalAccess(code);
        return new SecurityException("Personal data unavailable");
    }

    private static void requireReader(RunContext context) {
        context.cancellation().throwIfCancelled();
        if (!context.canReadPersonalData()) {
            throw denied(context, ToolResult.DenialCode.TOOL_DENIED);
        }
    }

    private ToolResult.DenialCode readRefusal(RunContext context, Operation operation, String name) {
        requireReader(context);
        var decision = refusal(context, operation, name);
        context.cancellation().throwIfCancelled();
        if (decision == null) {
            // A storage policy can wait while the calling tool loses access.
            requireReader(context);
        }
        return decision;
    }

    private boolean canWrite(ToolContext context, Operation operation, String name) {
        // A stop before a conditional write is a known no-op. Let the handler return normally so the
        // operation is not mistaken for an unconfirmed external effect when the run is cancelled.
        if (context.cancellation().isCancelled()) {
            return false;
        }
        var decision = refusal(context, operation, name);
        if (decision != null) {
            context.denyPersonalAccess(decision);
        }
        return !context.cancellation().isCancelled() && decision == null && context.canUpdatePersonalData();
    }

    @SuppressWarnings("removal")
    private ToolResult.DenialCode refusal(RunContext context, Operation operation, String name) {
        if (!context.privateContext()) {
            return ToolResult.DenialCode.TOOL_DENIED;
        }
        try {
            return policy.allows(context.withoutToolAccess(), operation, name) ? null : ToolResult.DenialCode.TOOL_DENIED;
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable failure) {
            if (failure instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
            return ToolResult.DenialCode.TOOL_AUTH_ERROR;
        }
    }
}
