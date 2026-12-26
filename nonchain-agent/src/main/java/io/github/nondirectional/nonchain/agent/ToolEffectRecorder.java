package io.github.nondirectional.nonchain.agent;

/**
 * A trusted host's concurrent, per-owner operation log. Store each update before returning.
 * A pending record without a terminal update requires reconciliation with the external service.
 */
@FunctionalInterface
public interface ToolEffectRecorder {
    void record(SessionKey owner, ToolEffect effect) throws Exception;
}
