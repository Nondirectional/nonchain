package io.github.nondirectional.nonchain.agent;

import java.util.Objects;

/** Runtime-wide recording policy. Content also requires per-request authorization. */
public final class Telemetry {
    private static final Telemetry OFF = new Telemetry(null, null);

    final TraceStore store;
    final TracePolicy policy;

    private Telemetry(TraceStore store, TracePolicy policy) {
        this.store = store;
        this.policy = policy;
    }

    public static Telemetry off() {
        return OFF;
    }

    public static Telemetry metadata(TraceStore store) {
        return new Telemetry(Objects.requireNonNull(store, "store"), null);
    }

    public static Telemetry recording(TraceStore store, TracePolicy policy) {
        return new Telemetry(Objects.requireNonNull(store, "store"), Objects.requireNonNull(policy, "policy"));
    }
}
