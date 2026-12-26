package io.github.nondirectional.nonchain.agent;

import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** An immutable, ordered catalog. Registration alone never grants discovery or activation. */
public final class SkillCatalog {
    private static final String DELEGATE = "delegate_to_subagent";
    private static final Set<String> RESERVED = Set.of(DELEGATE, "get_subagent_result", "steer_subagent");
    private final Map<String, Skill> byName;
    private final List<String> names;

    private SkillCatalog(List<Skill> skills) {
        var registered = new LinkedHashMap<String, Skill>();
        for (var skill : skills) {
            if (RESERVED.contains(skill.name()) || registered.putIfAbsent(skill.name(), skill) != null) {
                throw conflict(skill.name());
            }
        }
        names = List.copyOf(registered.keySet());
        byName = Map.copyOf(registered);
    }

    public static SkillCatalog of(Skill... skills) {
        return new SkillCatalog(List.of(skills));
    }

    public List<String> names() {
        return names;
    }

    public boolean contains(String name) {
        return name != null && byName.containsKey(name);
    }

    public Skill get(String name) {
        if (!contains(name)) {
            throw new IllegalArgumentException("Unknown skill");
        }
        return byName.get(name);
    }

    void validateAgainst(ToolCatalog tools) {
        var taken = new HashSet<String>();
        for (var schema : tools.schemas()) {
            taken.add(schema.name());
        }
        var delegate = tools.find(DELEGATE);
        if (delegate != null && delegate.targets() != null) {
            taken.addAll(delegate.targets().names());
        }
        for (var name : names) {
            if (taken.contains(name)) {
                throw conflict(name);
            }
        }
    }

    private static IllegalStateException conflict(String name) {
        return new IllegalStateException("Conflicting skill name '" + name + "'");
    }

    @Override
    public String toString() {
        return "SkillCatalog[size=" + names.size() + "]";
    }
}
