package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;

import java.util.Objects;
import java.util.Optional;

/** A private file or preference. The scope excludes the session. Only a live value carries its provenance. */
public record VersionedText(RunIdentity identity, String agentId, String name, long version, Optional<Content> content) {
    /** A conditional operation never silently replaces a more recent value. */
    public enum Update { APPLIED, CONFLICT, DENIED }

    /** The session and run that supplied the current text. Neither is selected by the model. */
    public record Content(String text, String sessionId, RunId runId) {
        public Content {
            Objects.requireNonNull(text, "text");
            RunIdentity.identifier(sessionId, "sessionId");
            Objects.requireNonNull(runId, "runId");
        }

        @Override public String toString() {
            return "Content[redacted]";
        }
    }

    public VersionedText {
        Objects.requireNonNull(identity, "identity");
        RunIdentity.identifier(agentId, "agentId");
        RunIdentity.identifier(name, "name");
        Objects.requireNonNull(content, "content");
        if (version < 0 || version == 0 && content.isPresent()) {
            throw new IllegalArgumentException("Invalid text version");
        }
    }

    /** Version zero is reserved for a name that has never been written or cleared. */
    public static VersionedText missing(RunContext context, String name) {
        return new VersionedText(context.identity(), context.session().agentId(), name, 0, Optional.empty());
    }

    void checkOwner(RunContext context, String expectedName) {
        if (!identity.equals(context.identity()) || !agentId.equals(context.session().agentId())
                || !name.equals(expectedName)) {
            throw new IllegalStateException("Unexpected personal data owner or name");
        }
    }

    @Override public String toString() {
        return "VersionedText[version=" + version + "]";
    }
}
