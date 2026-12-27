package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolSchema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Visible descriptions and execution allow-list are built together for one step. */
record ToolDiscovery(List<ToolSchema> schemas, Map<String, Entry> entries, Map<String, Skill> skills) {
    record Entry(Tool<?, ?> tool, List<String> targets) {
        Entry {
            targets = List.copyOf(targets);
        }

        @Override
        public String toString() {
            return "Entry[redacted]";
        }
    }

    ToolDiscovery {
        schemas = List.copyOf(schemas);
        entries = Map.copyOf(entries);
        skills = Map.copyOf(skills);
    }

    static ToolDiscovery collect(Run run, ToolAuthorization policy) {
        var context = new ToolContext(run);
        var catalog = run.spec.tools();
        var visible = new ArrayList<ToolSchema>();
        var entries = new LinkedHashMap<String, Entry>();
        for (var schema : catalog.schemas()) {
            var name = schema.name();
            var tool = catalog.find(name);
            var targets = tool.targets();
            if (targets == null) {
                if (allowed(context, policy, name, null)) {
                    visible.add(schema);
                    entries.put(name, new Entry(tool, List.of()));
                }
            } else {
                var permitted = targets.names().stream()
                        .filter(target -> allowed(context, policy, name, target)).toList();
                if (!permitted.isEmpty()) {
                    visible.add(targets.restrict(schema, permitted));
                    entries.put(name, new Entry(tool, permitted));
                }
            }
        }
        var skills = new LinkedHashMap<String, Skill>();
        var definitions = run.spec.skills();
        for (var name : definitions.names()) {
            if (allowed(context, policy, name, null)) {
                var skill = definitions.get(name);
                visible.add(skill.schema());
                skills.put(name, skill);
            }
        }
        var children = run.spec.delegations();
        var permitted = children.names().stream()
                .filter(target -> allowed(context, policy, DelegationCatalog.DELEGATE, target)).toList();
        if (!permitted.isEmpty()) {
            visible.add(children.schema(permitted));
            entries.put(DelegationCatalog.DELEGATE, new Entry(children.delegate(), permitted));
            for (var control : DelegationCatalog.CONTROLS) {
                var name = control.schema().name();
                var targets = permitted.stream().filter(target -> allowed(context, policy, name, target)).toList();
                if (!targets.isEmpty()) {
                    visible.add(control.schema());
                    entries.put(name, new Entry(control, targets));
                }
            }
        }
        return new ToolDiscovery(visible, entries, skills);
    }

    private static boolean allowed(ToolContext context, ToolAuthorization policy, String name, String target) {
        context.cancellation().throwIfCancelled();
        return check(policy, new ToolAccess(context, name, target, null, Map.of())) == null;
    }

    /** Check the current run on both sides of a host policy callback. */
    static ToolResult checkCurrent(Run run, ToolAuthorization policy, ToolAccess access) {
        var stopped = ToolDispatcher.stopped(run);
        if (stopped != null) {
            return stopped;
        }
        var denied = check(policy, access);
        return denied != null ? denied : ToolDispatcher.stopped(run);
    }

    /** The only representation of a host denial that can cross into events, messages and traces. */
    @SuppressWarnings("removal")
    static ToolResult.Denied check(ToolAuthorization policy, ToolAccess access) {
        try {
            return policy.allows(access) ? null : new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED);
        } catch (VirtualMachineError | ThreadDeath fatal) {
            throw fatal;
        } catch (Throwable rejected) {
            return new ToolResult.Denied(ToolResult.DenialCode.TOOL_AUTH_ERROR);
        }
    }
}
