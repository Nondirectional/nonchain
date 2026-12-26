package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ChatModel;

import java.util.Objects;

/** Shareable definition. The host owns the model and must supply a concurrency-safe implementation. */
public final class AgentSpec {
    private final String name;
    private final String instructions;
    private final ChatModel model;
    private final ToolCatalog tools;
    private final SkillCatalog skills;
    private final int maxSteps;
    private final int graceTurns;

    private AgentSpec(Builder builder) {
        name = RunIdentity.identifier(builder.name, "name");
        instructions = Objects.requireNonNull(builder.instructions, "instructions");
        model = Objects.requireNonNull(builder.model, "model");
        tools = builder.tools;
        skills = builder.skills;
        skills.validateAgainst(tools);
        maxSteps = builder.maxSteps;
        graceTurns = builder.graceTurns;
        if (maxSteps <= 0 || graceTurns < 0 || (long) maxSteps + graceTurns > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("Invalid step or grace limit");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    /** Stable agent identifier, also used to scope sessions. */
    public String name() {
        return name;
    }

    public String instructions() {
        return instructions;
    }

    public ChatModel model() {
        return model;
    }

    public ToolCatalog tools() {
        return tools;
    }

    public SkillCatalog skills() {
        return skills;
    }

    public int maxSteps() {
        return maxSteps;
    }

    public int graceTurns() {
        return graceTurns;
    }

    public static final class Builder {
        private String name;
        private String instructions = "";
        private ChatModel model;
        private ToolCatalog tools = ToolCatalog.of();
        private SkillCatalog skills = SkillCatalog.of();
        private int maxSteps = 10;
        private int graceTurns = 3;

        private Builder() {}

        public Builder name(String value) {
            name = value;
            return this;
        }

        public Builder instructions(String value) {
            instructions = value;
            return this;
        }

        public Builder model(ChatModel value) {
            model = value;
            return this;
        }

        /** Replace the catalog. Registration grants no execution rights. */
        public Builder tools(Tool<?, ?>... value) {
            return tools(ToolCatalog.of(value));
        }

        public Builder tools(ToolCatalog value) {
            tools = Objects.requireNonNull(value, "tools");
            return this;
        }

        /** Replace all skills. The runtime authorizes discovery and activation independently. */
        public Builder skills(Skill... value) {
            return skills(SkillCatalog.of(value));
        }

        public Builder skills(SkillCatalog value) {
            skills = Objects.requireNonNull(value, "skills");
            return this;
        }

        public Builder maxSteps(int value) {
            maxSteps = value;
            return this;
        }

        public Builder graceTurns(int value) {
            graceTurns = value;
            return this;
        }

        public AgentSpec build() {
            return new AgentSpec(this);
        }
    }
}
