package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolSchema;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/** Ordered, single-level targets. The model can invoke them only through the run's dispatcher. */
public final class DelegationCatalog {
    public static final String DELEGATE = "delegate_to_subagent";
    public static final String GET_RESULT = "get_subagent_result";
    public static final String STEER = "steer_subagent";
    static final Set<String> RESERVED = Set.of(DELEGATE, GET_RESULT, STEER);

    private record Query(String runId, Optional<Boolean> waitForCompletion) {}

    private record Steering(String runId, String message) {
        private Steering {
            if (message.isBlank()) {
                throw new IllegalArgumentException("Missing steering message");
            }
        }
    }

    static final List<Tool<?, ?>> CONTROLS = List.of(
            builtin(GET_RESULT, "Get a background result once. Set waitForCompletion to true to wait, "
                    + "otherwise poll for PENDING or RUNNING.", Query.class),
            builtin(STEER, "Send a message to a pending or running background task.", Steering.class));

    private static <T extends Record> Tool<T, String> builtin(String name, String description, Class<T> input) {
        return Tool.define(name, description, input, String.class, (context, task) -> {
            throw new IllegalStateException("Delegation requires an active parent run");
        });
    }

    private record Task(String target, String task, Optional<Boolean> background) {
        private Task {
            if (task.isBlank()) {
                throw new IllegalArgumentException("Missing task");
            }
        }
    }

    private final Map<String, Delegation> byName;
    private final List<String> names;
    private final Tool<?, ?> delegate;

    DelegationCatalog(List<Delegation> targets, String owner, ToolCatalog tools, SkillCatalog skills) {
        var registered = new LinkedHashMap<String, Delegation>();
        for (var target : targets) {
            var name = target.name();
            if (owner.equals(name) || RESERVED.contains(name) || tools.find(name) != null || skills.contains(name)
                    || registered.putIfAbsent(name, target) != null) {
                throw new IllegalStateException("Conflicting delegation name '" + name + "'");
            }
            for (var skill : target.userSkills) {
                if (!skills.contains(skill) || !skills.get(skill).userMessage()) {
                    throw new IllegalStateException("Expected a parent skill using the user role");
                }
            }
        }
        byName = Map.copyOf(registered);
        names = List.copyOf(registered.keySet());
        if (names.isEmpty()) {
            delegate = null;
        } else {
            for (var name : RESERVED) {
                if (tools.find(name) != null) {
                    throw new IllegalStateException("Conflicting delegation tool '" + name + "'");
                }
            }
            delegate = builtin(DELEGATE, "Delegate a task", Task.class)
                    .targets("target", names.toArray(String[]::new));
        }
    }

    public List<String> names() {
        return names;
    }

    public boolean contains(String name) {
        return name != null && byName.containsKey(name);
    }

    public Delegation get(String name) {
        if (!contains(name)) {
            throw new IllegalArgumentException("Unknown delegation target");
        }
        return byName.get(name);
    }

    Tool<?, ?> delegate() {
        return delegate;
    }

    ToolSchema schema(List<String> permitted) {
        var descriptions = new LinkedHashMap<String, String>();
        for (var name : permitted) {
            descriptions.put(name, get(name).description());
        }
        var schema = delegate.targets().restrict(delegate.schema(), permitted);
        return new ToolSchema(DELEGATE, "Delegate a task to one target. Set background to true to return "
                + "a run ID immediately. Targets: " + StoredJson.write(descriptions), schema.parameters());
    }

    @Override
    public String toString() {
        return "DelegationCatalog[size=" + names.size() + "]";
    }
}
