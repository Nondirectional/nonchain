package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.CancellationToken;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.TextPart;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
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
    private final Consumer<String> thinking;
    private final List<Notice> notices;
    private final Consumer<RunNotice> noticeSink;
    private final boolean allowContentRecording;
    private final Consumer<RunEvent> events;
    private final Consumer<ChildProgress> childProgress;
    private final Map<ResourceKey<?>, Object> resources;

    private RunRequest(Builder builder) {
        identity = Objects.requireNonNull(builder.identity, "identity");
        sessionId = RunIdentity.identifier(builder.sessionId, "sessionId");
        input = Objects.requireNonNull(builder.input, "input");
        if (input.role() != Message.Role.USER
                || input.parts().stream().allMatch(part -> part instanceof TextPart text && text.value().isBlank())) {
            throw new IllegalArgumentException("Expected a nonempty user message");
        }
        // Resource bindings outlive individual tool calls. Close recording before the first host callback.
        privateContext = builder.privateContext || builder.resources.values().stream()
                .anyMatch(resource -> resource instanceof Workspace || resource instanceof LongTermMemory);
        cancellation = Objects.requireNonNull(builder.cancellation, "cancellation");
        modelCallBudget = builder.modelCallBudget;
        if (modelCallBudget < 0) {
            throw new IllegalArgumentException("Model call budget must be nonnegative");
        }
        text = builder.text;
        thinking = builder.thinking;
        notices = List.copyOf(builder.notices);
        noticeSink = builder.noticeSink;
        allowContentRecording = builder.allowContentRecording && !privateContext;
        events = builder.events;
        childProgress = builder.childProgress;
        resources = Map.copyOf(builder.resources);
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

    /** A hard bound on model calls in this run, including summaries and grace turns. Zero prevents all sends. */
    public int modelCallBudget() {
        return modelCallBudget;
    }

    public boolean streaming() {
        return text != null || thinking != null;
    }

    Consumer<String> text() {
        return text;
    }

    /** Whether the host explicitly permits applying its redaction policy to this request. */
    public boolean allowContentRecording() {
        return allowContentRecording;
    }

    Consumer<String> thinking() {
        return thinking;
    }

    void deliverNotices(RunId id) {
        if (noticeSink != null) {
            for (var notice : notices) {
                Observers.deliver(() -> noticeSink.accept(new RunNotice(id, notice.kind, notice.text)));
            }
        }
    }

    private record Notice(String kind, String text) {}

    Map<ResourceKey<?>, Object> resources() {
        return resources;
    }

    Consumer<RunEvent> events() {
        return events;
    }

    void report(ChildProgress progress) {
        if (childProgress != null) {
            Observers.deliver(() -> childProgress.accept(progress));
        }
    }

    RunRequest child(Delegation target, String task, CancellationToken signal, Consumer<RunEvent> listener) {
        var builder = builder().identity(identity).sessionId(sessionId).input(task).privateContext(true)
                .modelCallBudget(target.modelCallBudget).cancellation(signal).onEvent(listener);
        builder.resources.putAll(resources);
        if (streaming()) {
            // Preserve the transport, never forward raw child deltas to the parent's output channels.
            builder.onText(ignored -> {});
        }
        return builder.build();
    }

    public static final class Builder {
        private RunIdentity identity;
        private String sessionId;
        private Message input;
        private boolean privateContext;
        private CancellationToken cancellation = CancellationToken.NONE;
        private int modelCallBudget = Integer.MAX_VALUE;
        private Consumer<String> text;
        private Consumer<String> thinking;
        private final List<Notice> notices = new ArrayList<>();
        private Consumer<RunNotice> noticeSink;
        private boolean allowContentRecording;
        private Consumer<RunEvent> events = ignored -> {};
        private Consumer<ChildProgress> childProgress;
        private final Map<ResourceKey<?>, Object> resources = new HashMap<>();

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

        /**
         * Borrow the value for this run. Building freezes bindings without transferring ownership.
         * Binding a Workspace or LongTermMemory makes the entire request private.
         */
        public <T> Builder resource(ResourceKey<T> key, T value) {
            resources.put(key, Objects.requireNonNull(key, "resource key").checked(value));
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

        /** Explicitly authorize a separate reasoning-delta consumer. Never routed to progress or tracing. */
        public Builder onThinking(Consumer<String> listener) {
            thinking = Objects.requireNonNull(listener, "thinking listener");
            return this;
        }

        /** A UI-only message. It is dropped when no notice consumer has been authorized. */
        public Builder notice(String kind, String value) {
            notices.add(new Notice(kind, Objects.requireNonNull(value, "notice text")));
            return this;
        }

        public Builder onNotice(Consumer<RunNotice> listener) {
            noticeSink = Objects.requireNonNull(listener, "notice listener");
            return this;
        }

        /** Also requires an explicit host recording policy. Private context always overrides this option. */
        public Builder allowContentRecording(boolean value) {
            allowContentRecording = value;
            return this;
        }

        /** Receive progress from the start, independently of the chosen model transport. */
        public Builder onEvent(Consumer<RunEvent> listener) {
            events = Objects.requireNonNull(listener, "event listener");
            return this;
        }

        /** Subscribe separately to child metadata. Concurrent children can report on different threads. */
        public Builder onChildProgress(Consumer<ChildProgress> listener) {
            childProgress = Objects.requireNonNull(listener, "child progress");
            return this;
        }

        public RunRequest build() {
            return new RunRequest(this);
        }
    }
}
