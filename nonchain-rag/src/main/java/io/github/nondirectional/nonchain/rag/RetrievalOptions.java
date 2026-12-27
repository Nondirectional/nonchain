package io.github.nondirectional.nonchain.rag;

import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.function.Consumer;

/** Immutable host configuration. Diagnostic output and telemetry are independent opt-ins. */
public final class RetrievalOptions {
    private final RetrievalWindows windows;
    private final Fusion fusion;
    private final Reranker reranker;
    private final boolean diagnostics;
    private final Consumer<RetrievalDiagnostics> trace;

    private RetrievalOptions(Builder builder) {
        windows = builder.windows;
        fusion = builder.fusion;
        reranker = builder.reranker;
        diagnostics = builder.diagnostics;
        trace = builder.trace;
    }

    public static Builder builder() {
        return new Builder();
    }

    public RetrievalWindows windows() {
        return windows;
    }

    public Fusion fusion() {
        return fusion;
    }

    public Optional<Reranker> reranker() {
        return Optional.ofNullable(reranker);
    }

    @SuppressWarnings("removal")
    RetrievalResponse finish(List<SearchResult> results, RetrievalDiagnostics data) {
        var response = new RetrievalResponse(results, diagnostics ? Optional.of(data) : Optional.empty());
        if (trace != null) {
            try {
                trace.accept(data);
            } catch (VirtualMachineError | ThreadDeath fatal) {
                throw fatal;
            } catch (Throwable ignored) {
                // Observers cannot turn a completed retrieval into a failed or empty one.
            }
        }
        return response;
    }

    public static final class Builder {
        private RetrievalWindows windows = RetrievalWindows.defaults();
        private Fusion fusion = Fusion.defaults();
        private Reranker reranker;
        private boolean diagnostics;
        private Consumer<RetrievalDiagnostics> trace;

        private Builder() {}

        public Builder windows(RetrievalWindows windows) {
            this.windows = Objects.requireNonNull(windows, "windows");
            return this;
        }

        public Builder fusion(Fusion fusion) {
            this.fusion = Objects.requireNonNull(fusion, "fusion");
            return this;
        }

        public Builder reranker(Reranker reranker) {
            this.reranker = Objects.requireNonNull(reranker, "reranker");
            return this;
        }

        public Builder diagnostics(boolean enabled) {
            diagnostics = enabled;
            return this;
        }

        public Builder trace(Consumer<RetrievalDiagnostics> sink) {
            trace = Objects.requireNonNull(sink, "sink");
            return this;
        }

        public RetrievalOptions build() {
            return new RetrievalOptions(this);
        }
    }
}
