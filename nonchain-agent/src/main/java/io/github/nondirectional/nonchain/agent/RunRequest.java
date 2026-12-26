package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.TextPart;

import java.util.Objects;

/** Host-supplied scope and user input for a single run. Only the cancellation signal is live. */
public final class RunRequest {
    private final RunIdentity identity;
    private final String sessionId;
    private final Message input;
    private final boolean privateContext;
    private final CancellationToken cancellation;

    private RunRequest(Builder builder) {
        identity = Objects.requireNonNull(builder.identity, "identity");
        sessionId = RunIdentity.identifier(builder.sessionId, "sessionId");
        input = Objects.requireNonNull(builder.input, "input");
        if (input.role() != Message.Role.USER
                || input.parts().stream().allMatch(part -> part instanceof TextPart text && text.value().isBlank())) {
            throw new IllegalArgumentException("Expected a nonempty user message");
        }
        privateContext = builder.privateContext;
        cancellation = Objects.requireNonNull(builder.cancellation, "cancellation");
    }

    public static Builder builder() {
        return new Builder();
    }

    public RunIdentity identity() {
        return identity;
    }

    public String sessionId() {
        return sessionId;
    }

    public Message input() {
        return input;
    }

    public boolean privateContext() {
        return privateContext;
    }

    public CancellationToken cancellation() {
        return cancellation;
    }

    public static final class Builder {
        private RunIdentity identity;
        private String sessionId;
        private Message input;
        private boolean privateContext;
        private CancellationToken cancellation = CancellationToken.NONE;

        private Builder() {}

        public Builder identity(RunIdentity value) {
            identity = value;
            return this;
        }

        public Builder sessionId(String value) {
            sessionId = value;
            return this;
        }

        public Builder input(String value) {
            return input(Message.user(value));
        }

        public Builder input(Message value) {
            input = value;
            return this;
        }

        public Builder privateContext(boolean value) {
            privateContext = value;
            return this;
        }

        public Builder cancellation(CancellationToken value) {
            cancellation = value;
            return this;
        }

        public RunRequest build() {
            return new RunRequest(this);
        }
    }
}
