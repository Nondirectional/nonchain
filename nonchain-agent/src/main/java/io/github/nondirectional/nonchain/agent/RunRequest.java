package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.TextPart;

import java.util.Objects;
import java.util.function.Consumer;

/** Immutable input and callbacks for a single run. The cancellation signal is read live. */
public final class RunRequest {
    private final RunIdentity identity;
    private final String sessionId;
    private final Message input;
    private final boolean privateContext;
    private final CancellationToken cancellation;
    private final int modelCallBudget;
    private final Consumer<String> text;
    private final Consumer<RunEvent> events;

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
        modelCallBudget = builder.modelCallBudget;
        if (modelCallBudget < 0) {
            throw new IllegalArgumentException("Model call budget must be nonnegative");
        }
        text = builder.text;
        events = builder.events;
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

    /** A hard bound on model calls in this run, including grace turns. Zero prevents all sends. */
    public int modelCallBudget() {
        return modelCallBudget;
    }

    public boolean streaming() {
        return text != null;
    }

    Consumer<String> text() {
        return text;
    }

    Consumer<RunEvent> events() {
        return events;
    }

    public static final class Builder {
        private RunIdentity identity;
        private String sessionId;
        private Message input;
        private boolean privateContext;
        private CancellationToken cancellation = CancellationToken.NONE;
        private int modelCallBudget = Integer.MAX_VALUE;
        private Consumer<String> text;
        private Consumer<RunEvent> events = ignored -> {};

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

        public Builder modelCallBudget(int value) {
            modelCallBudget = value;
            return this;
        }

        /** Enable model streaming and deliver only text deltas to this trusted output sink. */
        public Builder onText(Consumer<String> listener) {
            text = Objects.requireNonNull(listener, "text listener");
            return this;
        }

        /** Receive progress from the start, independently of the chosen model transport. */
        public Builder onEvent(Consumer<RunEvent> listener) {
            events = Objects.requireNonNull(listener, "event listener");
            return this;
        }

        public RunRequest build() {
            return new RunRequest(this);
        }
    }
}
