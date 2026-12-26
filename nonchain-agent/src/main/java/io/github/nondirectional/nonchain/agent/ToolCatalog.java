package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ToolSchema;

import java.lang.reflect.Method;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Immutable registration snapshot. A description alone never grants permission to execute. */
public final class ToolCatalog {
    private final Map<String, Tool<?, ?>> byName;
    private final List<ToolSchema> schemas;

    private ToolCatalog(List<Tool<?, ?>> tools) {
        var registered = new LinkedHashMap<String, Tool<?, ?>>();
        for (var tool : tools) {
            if (registered.putIfAbsent(tool.schema().name(), tool) != null) {
                throw new IllegalArgumentException("Duplicate tool name");
            }
        }
        byName = Map.copyOf(registered);
        schemas = registered.values().stream().map(Tool::schema).toList();
    }

    /** Keep the caller's definition order. */
    public static ToolCatalog of(Tool<?, ?>... tools) {
        return new ToolCatalog(List.of(tools));
    }

    /** Scan methods declared on this instance's class, sorted by tool name for stable prompts. */
    public static ToolCatalog scan(Object target) {
        Objects.requireNonNull(target, "target");
        var methods = Arrays.stream(target.getClass().getDeclaredMethods())
                .filter(method -> !method.isBridge() && !method.isSynthetic() && method.isAnnotationPresent(ToolDef.class))
                .sorted(Comparator.comparing(method -> method.getAnnotation(ToolDef.class).name()))
                .toList();
        if (methods.isEmpty()) {
            throw new IllegalArgumentException("No annotated tools on this class");
        }
        var tools = new ArrayList<Tool<?, ?>>();
        for (Method method : methods) {
            tools.add(Tool.annotated(target, method));
        }
        return new ToolCatalog(tools);
    }

    /** All registered schemas for host inspection. Run-time discovery must apply authorization before dispatch. */
    public List<ToolSchema> schemas() {
        return schemas;
    }

    Tool<?, ?> find(String name) {
        return byName.get(name);
    }

    @Override
    public String toString() {
        return "ToolCatalog[size=" + schemas.size() + "]";
    }
}
