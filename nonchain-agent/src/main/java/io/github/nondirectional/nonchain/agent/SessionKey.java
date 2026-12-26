package io.github.nondirectional.nonchain.agent;

import java.util.Objects;

/** Four distinct scope components. Never derive them from model-visible text. */
public record SessionKey(RunIdentity identity, String agentId, String sessionId) {
    public SessionKey {
        Objects.requireNonNull(identity, "identity");
        RunIdentity.identifier(agentId, "agentId");
        RunIdentity.identifier(sessionId, "sessionId");
    }

    public static SessionKey of(AgentSpec spec, RunRequest request) {
        return new SessionKey(request.identity(), spec.name(), request.sessionId());
    }

    @Override
    public String toString() {
        return "SessionKey[redacted]";
    }
}
