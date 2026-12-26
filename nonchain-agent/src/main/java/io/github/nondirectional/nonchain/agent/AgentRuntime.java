package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Objects;
import java.util.function.BiConsumer;

/** Application-scoped entry point. User-specific data belongs to a single run. */
public final class AgentRuntime {
    private final RunEngine engine;

    private AgentRuntime(Builder builder) {
        engine = new RunEngine(ToolDispatcher.NONE, builder.diagnostics);
    }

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
        private BiConsumer<RunId, RuntimeException> diagnostics = (id, failure) -> {};

        private Builder() {}

        /** Trusted host diagnostics. Exceptions may contain sensitive data. Disabled on private runs. */
        public Builder diagnostics(BiConsumer<RunId, RuntimeException> listener) {
            diagnostics = Objects.requireNonNull(listener, "diagnostics");
            return this;
        }

        public AgentRuntime build() {
            return new AgentRuntime(this);
        }
    }
}
