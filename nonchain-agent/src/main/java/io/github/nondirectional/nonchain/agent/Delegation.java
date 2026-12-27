package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.function.BiFunction;
import java.util.function.Predicate;
import java.util.function.UnaryOperator;

/** Immutable permissions and execution options for one child. Host callbacks must support concurrent runs. */
public final class Delegation {
    private final AgentSpec agent;
    private final String description;
    final boolean inheritContext;
    final UnaryOperator<List<Message>> history;
    final Set<String> userSkills;
    final SessionStore sessions;
    final int modelCallBudget;
    final ToolAuthorization authorization;
    final List<Predicate<ToolAccess>> before;
    final List<BiFunction<ToolAccess, ToolResult.Executed, ToolResult.Executed>> after;

    private Delegation(Builder builder) {
        agent = builder.agent;
        if (!agent.delegations().names().isEmpty()) {
            throw new IllegalStateException("Nested delegation is not supported");
        }
        for (var name : DelegationCatalog.RESERVED) {
            if (agent.tools().find(name) != null) {
                throw new IllegalStateException("Conflicting child tool '" + name + "'");
            }
        }
        if (agent.instructions().isBlank()) {
            throw new IllegalStateException("A child must have its own instructions");
        }
        description = RunIdentity.identifier(builder.description, "description");
        inheritContext = builder.inheritContext;
        history = builder.history;
        userSkills = builder.userSkills;
        sessions = builder.sessions;
        modelCallBudget = builder.modelCallBudget;
        authorization = builder.authorization;
        before = List.copyOf(builder.before);
        after = List.copyOf(builder.after);
    }

    public static Builder to(AgentSpec agent) {
        return new Builder(agent);
    }

    public AgentSpec agent() {
        return agent;
    }

    public String name() {
        return agent.name();
    }

    public String description() {
        return description;
    }

    public static final class Builder {
        private final AgentSpec agent;
        private String description;
        private boolean inheritContext;
        private UnaryOperator<List<Message>> history;
        private Set<String> userSkills = Set.of();
        private SessionStore sessions;
        private int modelCallBudget = Integer.MAX_VALUE;
        private ToolAuthorization authorization = access -> true;
        private final List<Predicate<ToolAccess>> before = new ArrayList<>();
        private final List<BiFunction<ToolAccess, ToolResult.Executed, ToolResult.Executed>> after = new ArrayList<>();

        private Builder(AgentSpec agent) {
            this.agent = Objects.requireNonNull(agent, "agent");
            description = agent.name();
        }

        /** Public model-facing description. Defaults to the name, never the child's instructions. */
        public Builder description(String value) {
            description = value;
            return this;
        }

        /** Share current reference data with this target. Platform and parent instructions stay local. */
        public Builder inheritContext() {
            inheritContext = true;
            return this;
        }

        /** Select original interactions for an empty child session. Incomplete tool groups are omitted. */
        public Builder selectHistory(UnaryOperator<List<Message>> selector) {
            history = Objects.requireNonNull(selector, "history selector");
            return this;
        }

        /** Permit only these activated parent skills, each explicitly configured for the user role. */
        public Builder inheritUserSkills(String... names) {
            userSkills = Set.of(names);
            return this;
        }

        /** Resume under the child agent's authenticated session key. No shared history by default. */
        public Builder resumeWith(SessionStore store) {
            sessions = Objects.requireNonNull(store, "session store");
            return this;
        }

        /** Further restrict the host policy for tools and skills inside this child. */
        public Builder authorization(ToolAuthorization value) {
            authorization = Objects.requireNonNull(value, "authorization");
            return this;
        }

        public Builder modelCallBudget(int value) {
            if (value < 0) {
                throw new IllegalArgumentException("Model call budget must be nonnegative");
            }
            modelCallBudget = value;
            return this;
        }

        public Builder beforeToolCall(Predicate<ToolAccess> guard) {
            before.add(Objects.requireNonNull(guard, "before tool call"));
            return this;
        }

        public Builder afterToolCall(BiFunction<ToolAccess, ToolResult.Executed, ToolResult.Executed> transform) {
            after.add(Objects.requireNonNull(transform, "after tool call"));
            return this;
        }

        public Delegation build() {
            return new Delegation(this);
        }
    }
}
