package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolSchema;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Visible descriptions and execution allow-list are built together for one step. */
record ToolDiscovery(List<ToolSchema> schemas, Map<String, Entry> entries) {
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
        return new ToolDiscovery(visible, entries);
    }

    private static boolean allowed(ToolContext context, ToolAuthorization policy, String name, String target) {
        context.cancellation().throwIfCancelled();
        return check(policy, new ToolAccess(context, name, target, null, Map.of())) == null;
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
