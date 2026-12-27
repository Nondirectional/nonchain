package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ToolCall;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ConcurrentHashMap;

/** Workers load instructions. Only the run driver places them in the model's working copy. */
final class RunSkills {
    private final Map<String, Loaded> pending = new ConcurrentHashMap<>();
    private final List<Insertion> active = new ArrayList<>();
    private final List<Inherited> inherited = new ArrayList<>();

    List<Loaded> selected(Set<String> names) {
        return active.stream().map(Insertion::loaded)
                .filter(loaded -> loaded.skill.userMessage() && names.contains(loaded.skill.name())).toList();
    }

    void inherit(Run parent, Run child, List<Loaded> selected, ToolAuthorization policy) {
        var context = new ToolContext(child);
        for (var item : selected) {
            var name = item.skill.name();
            var call = item.permission.execution.callId().orElseThrow();
            var permission = new Permission(policy, new ToolAccess(context, name, null, null, Map.of()),
                    new ToolAccess(context, name, null, call, Map.of()));
            var owner = new ToolContext(parent, child);
            var original = item.permission;
            var parentGrant = new Permission(original.policy, original.discovery.inContext(owner),
                    original.execution.inContext(owner));
            var grant = new Inherited(parent, item, parentGrant, permission);
            if (grant.allowed(child)) {
                inherited.add(grant);
            }
        }
    }

    List<Message> inheritedInstructions() {
        return inherited.stream().map(entry -> entry.item.instruction(false)).toList();
    }

    ToolDispatcher.Stop activate(Run run, ToolCall call, Skill skill, ToolAuthorization policy) {
        Skill.validateArguments(call.arguments());
        var context = new ToolContext(run);
        var permission = new Permission(policy, new ToolAccess(context, skill.name(), null, null, Map.of()),
                new ToolAccess(context, skill.name(), null, call.id(), Map.of()));
        var stopped = permission.check(run);
        if (stopped != null) {
            return new ToolDispatcher.Stop(stopped);
        }
        String body;
        try {
            body = skill.load();
        } catch (CancellationException cancelled) {
            // Cancellation of a loader's dependency alone does not stop unrelated actions.
            return new ToolDispatcher.Stop(run.observeCancellation() ? new ToolResult.Cancelled() : new ToolResult.Failed());
        }
        stopped = permission.check(run);
        if (stopped != null) {
            return new ToolDispatcher.Stop(stopped);
        }
        pending.put(call.id(), new Loaded(skill, body, permission));
        return new ToolDispatcher.Stop(new ToolResult.Success("Skill " + skill.name() + " 已加载"));
    }

    /** The response guarantees unique IDs within this group, but later groups may reuse them. */
    void complete(Run run, Step step) {
        if (pending.isEmpty()) {
            return;
        }
        int boundary = run.state.messageCount();
        for (int i = 0; i < step.toolResults().size(); i++) {
            var action = step.toolResults().get(i);
            var loaded = pending.remove(action.callId());
            if (loaded != null && action.result() instanceof ToolResult.Success) {
                active.add(new Insertion(boundary, loaded));
                run.emit(new RunEvent.SkillActivated(run.id, step.number(), i + 1));
            }
        }
    }

    void retainAuthorized(Run run, ModelRequest original) {
        inherited.removeIf(entry -> !entry.allowed(run));
        active.removeIf(entry -> !entry.loaded.visible(original) || entry.loaded.permission.check(run) != null);
    }

    List<Message> inject(List<Message> base, boolean multipleSystemMessages) {
        if (active.isEmpty()) {
            return base;
        }
        var messages = new ArrayList<Message>(base.size() + active.size());
        int offset = 0;
        for (var entry : active) {
            messages.addAll(base.subList(offset, entry.boundary));
            messages.add(entry.loaded.instruction(multipleSystemMessages));
            offset = entry.boundary;
        }
        messages.addAll(base.subList(offset, base.size()));
        return List.copyOf(messages);
    }

    boolean hasInstructions() {
        return !active.isEmpty() || !inherited.isEmpty();
    }

    boolean hasSystemInstruction() {
        return active.stream().anyMatch(entry -> !entry.loaded.skill.userMessage());
    }

    /** Capability reads and preparation run host code. Do not hand off a stale copy after revocation. */
    void checkAccess(Run run) {
        for (var entry : inherited) {
            if (!entry.allowed(run)) {
                throw new IllegalStateException("Inherited skill access changed during model preparation");
            }
        }
        for (var entry : active) {
            if (entry.loaded.permission.check(run) != null) {
                throw new IllegalStateException("Skill access changed during model preparation");
            }
        }
    }

    private record Insertion(int boundary, Loaded loaded) {}

    private record Permission(ToolAuthorization policy, ToolAccess discovery, ToolAccess execution) {
        ToolResult check(Run run) {
            var stopped = ToolDiscovery.checkCurrent(run, policy, discovery);
            if (stopped instanceof ToolResult.Denied) {
                return ToolDispatcher.UNAVAILABLE;
            }
            return stopped != null ? stopped : ToolDiscovery.checkCurrent(run, policy, execution);
        }

        @Override
        public String toString() {
            return "Permission[redacted]";
        }
    }

    private record Inherited(Run parent, Loaded item, Permission parentGrant, Permission permission) {
        boolean allowed(Run child) {
            return parentAllows(child) && permission.check(child) == null && parentAllows(child);
        }

        private boolean parentAllows(Run child) {
            var hidden = TraceScope.hideForeign(parent.id);
            try (hidden) {
                return parentGrant.check(child) == null;
            }
        }
    }

    record Loaded(Skill skill, String body, Permission permission) {
        boolean visible(ModelRequest request) {
            return request.tools().stream().anyMatch(schema -> schema.name().equals(skill.name()));
        }

        Message instruction(boolean multipleSystemMessages) {
            if (skill.userMessage()) {
                return Message.user("[Skill: " + skill.name() + "]\n" + body);
            }
            return multipleSystemMessages ? Message.system(body)
                    : Message.user("[Framework System Instruction]\n" + body);
        }

        @Override
        public String toString() {
            return "Loaded[redacted]";
        }
    }
}
