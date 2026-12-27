package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.core.RunId;

import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Authenticated host scope for one run. Its identity and resources never come from model arguments. */
public sealed class RunContext permits ToolContext {
    private final RunId runId;
    private final ChildLink origin;
    private final SessionKey session;
    private final CancellationToken cancellation;
    private final boolean privateContext;
    private final Map<ResourceKey<?>, Object> resources;
    private final Consumer<ToolResult.DenialCode> rejection;
    private final BooleanSupplier reader;

    RunContext(Run run) {
        this(run, run.workerCancellation, null, null);
    }

    RunContext(Run run, CancellationToken signal, BooleanSupplier reader, Consumer<ToolResult.DenialCode> rejection) {
        this.reader = reader;
        this.rejection = rejection;
        runId = run.id;
        origin = run.origin == null ? null : run.origin.link;
        session = run.session.key();
        cancellation = signal;
        privateContext = run.privateContext;
        resources = run.request.resources();
    }

    private RunContext(RunContext source) {
        runId = source.runId;
        origin = source.origin;
        session = source.session;
        cancellation = source.cancellation;
        privateContext = source.privateContext;
        resources = source.resources;
        reader = source.reader;
        rejection = source.rejection;
    }

    /** Check the current handler's permission before returning personal data, including from a read-only view. */
    public final boolean canReadPersonalData() {
        return privateContext && (reader == null || reader.getAsBoolean());
    }

    final void denyPersonalAccess(ToolResult.DenialCode code) {
        if (rejection != null) {
            rejection.accept(code);
        }
    }

    /**
     * Pass an authenticated read-only view to a helper or policy. A rejected personal data access
     * still belongs to the invoking handler. This view has no operation key or write permission.
     */
    public final RunContext withoutToolAccess() {
        return this instanceof ToolContext ? new RunContext(this) : this;
    }

    /** Present only when the runtime established this run as a child. */
    public Optional<ChildLink> origin() {
        return Optional.ofNullable(origin);
    }

    public RunId runId() {
        return runId;
    }

    public RunIdentity identity() {
        return session.identity();
    }

    public SessionKey session() {
        return session;
    }

    /** Effective privacy, including restrictions imposed by the runtime and resource bindings. */
    public boolean privateContext() {
        return privateContext;
    }

    public CancellationToken cancellation() {
        return cancellation;
    }

    public <T> Optional<T> get(ResourceKey<T> key) {
        Objects.requireNonNull(key, "resource key");
        return Optional.ofNullable(resources.get(key)).map(key::checked);
    }

    public <T> T require(ResourceKey<T> key) {
        return get(key).orElseThrow(() -> new IllegalStateException("Resource unavailable"));
    }

    @Override
    public String toString() {
        return "RunContext[redacted]";
    }
}
