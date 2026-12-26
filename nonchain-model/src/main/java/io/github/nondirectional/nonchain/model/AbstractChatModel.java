package io.github.nondirectional.nonchain.model;

import java.util.Iterator;
import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.MULTIPLE_SYSTEM_MESSAGES;
import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.STREAMING;

/** Common dispatch boundary for providers and local models. */
public abstract class AbstractChatModel implements ChatModel {
    private final ModelConfig config;

    protected AbstractChatModel(ModelConfig config) {
        this.config = Objects.requireNonNull(config, "config");
    }

    @Override
    public final ModelConfig config() {
        return config;
    }

    @Override
    public final ModelCapabilities capabilities() {
        return config.capabilities();
    }

    @Override
    public final ModelRequest prepare(ModelRequest request) {
        request.cancellation().throwIfCancelled();
        var resolved = request.resolve(config);
        var normalized = normalizeMessages(resolved.messages());
        if (normalized != resolved.messages()) {
            resolved = resolved.toBuilder().messages(normalized).build().resolve(config);
        }
        if (resolved.messages().stream().filter(m -> m.role() == Message.Role.SYSTEM).limit(2).count() == 2) {
            capabilities().require(MULTIPLE_SYSTEM_MESSAGES);
        }
        checkToolSequence(resolved.messages());
        resolved.cancellation().throwIfCancelled();
        return resolved;
    }

    /** Providers may adapt roles here. Repeated normalization must give the same messages. */
    protected List<Message> normalizeMessages(List<Message> messages) {
        return messages;
    }

    private static void checkToolSequence(List<Message> messages) {
        Iterator<ToolCall> pending = List.<ToolCall>of().iterator();
        for (var message : messages) {
            if (message.role() == Message.Role.TOOL) {
                if (!pending.hasNext() || !pending.next().id().equals(message.toolCallId())) {
                    throw new IllegalArgumentException("Unexpected or out-of-order tool result");
                }
            } else {
                if (pending.hasNext()) {
                    throw new IllegalArgumentException("Missing tool result before next message");
                }
                pending = message.toolCalls().iterator();
            }
        }
        if (pending.hasNext()) {
            throw new IllegalArgumentException("Missing tool result at end of input");
        }
    }

    @Override
    public final ModelResponse generate(ModelRequest request) {
        return Objects.requireNonNull(doGenerate(prepare(request)), "model response");
    }

    @Override
    public final ModelResponse stream(ModelRequest request, Consumer<ModelDelta> listener) {
        Objects.requireNonNull(listener, "listener");
        capabilities().require(STREAMING);
        var prepared = prepare(request);
        return Objects.requireNonNull(doStream(prepared, delta -> {
            prepared.cancellation().throwIfCancelled();
            listener.accept(Objects.requireNonNull(delta, "delta"));
        }), "model response");
    }

    /** Recheck the live cancellation signal after wire encoding and before sending. */
    protected abstract ModelResponse doGenerate(ModelRequest request);

    /** Required when advertising streaming. Apply the same final cancellation check as doGenerate. */
    protected ModelResponse doStream(ModelRequest request, Consumer<ModelDelta> listener) {
        throw new UnsupportedCapabilityException(STREAMING);
    }
}
