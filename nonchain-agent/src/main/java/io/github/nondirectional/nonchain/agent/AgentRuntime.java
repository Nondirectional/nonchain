package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Objects;
import java.util.function.BiConsumer;
import java.util.function.Consumer;

/** Application-scoped entry point. User-specific data belongs to a single run. */
public final class AgentRuntime {
    private final RunEngine engine;
    private final Telemetry telemetry;

    private AgentRuntime(Builder builder) {
        engine = new RunEngine(ToolDispatcher.NONE, builder.diagnostics);
        telemetry = builder.telemetry;
    }

    public static Builder builder() {
        return new Builder();
    }

    public RunResult run(AgentSpec spec, RunRequest request) {
        return engine.execute(createRun(spec, request, false));
    }

    /** Bind progress before the virtual thread can start. Text streaming is selected by the request. */
    public RunHandle start(AgentSpec spec, RunRequest request, Consumer<RunEvent> listener) {
        Objects.requireNonNull(listener, "listener");
        var run = createRun(spec, request, true);
        if (listener != request.events()) {
            run.control.events.subscribe(listener);
        }
        var handle = new RunHandle(run.control);
        Thread.ofVirtual().inheritInheritableThreadLocals(false)
                .uncaughtExceptionHandler((thread, failure) -> run.onWorkerFailure())
                .start(() -> engine.execute(run));
        return handle;
    }

    private Run createRun(AgentSpec spec, RunRequest request, boolean controlled) {
        Objects.requireNonNull(spec, "spec");
        Objects.requireNonNull(request, "request");
        return new Run(spec, request, Session.empty(SessionKey.of(spec, request)), controlled, telemetry);
    }

    public static final class Builder {
        private BiConsumer<RunId, RuntimeException> diagnostics = (id, failure) -> {};

        private Telemetry telemetry = Telemetry.off();

        private Builder() {}

        public Builder telemetry(Telemetry value) {
            telemetry = Objects.requireNonNull(value, "telemetry");
            return this;
        }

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
