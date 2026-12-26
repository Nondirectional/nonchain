package io.github.nondirectional.nonchain.agent;

import java.util.Objects;

/** Application-scoped entry point. User-specific data belongs to a single run. */
public final class AgentRuntime {
    private final RunEngine engine = new RunEngine();

    private AgentRuntime() {}

    public static Builder builder() {
        return new Builder();
    }

    public RunResult run(AgentSpec spec, RunRequest request) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(request, "request");
        var session = Session.empty(SessionKey.of(spec, request));
        return engine.execute(new Run(spec, request, session));
    }

    public static final class Builder {
        private Builder() {}

        public AgentRuntime build() {
            return new AgentRuntime();
        }
    }
}
