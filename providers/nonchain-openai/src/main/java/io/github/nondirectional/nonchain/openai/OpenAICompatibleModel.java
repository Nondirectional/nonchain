package io.github.nondirectional.nonchain.openai;

import com.openai.client.OpenAIClient;
import com.openai.core.http.StreamResponse;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.chat.completions.ChatCompletionCreateParams;
import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelDelta;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;

import java.util.List;
import java.util.Objects;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static io.github.nondirectional.nonchain.openai.ProviderException.sdk;

/** OpenAI Chat Completions transport. Injected SDK clients are borrowed. */
public final class OpenAICompatibleModel extends AbstractChatModel implements AutoCloseable {
    private final OpenAIClients clients;
    private final ChatRequestEncoder encoder;
    private final Consumer<ModelRequest> onRequest;
    private final Consumer<ModelResponse> onResponse;

    private OpenAICompatibleModel(Builder builder) {
        super(new ModelConfig(builder.model, builder.capabilities, builder.temperature,
                builder.maxOutputTokens, builder.topP));
        this.encoder = new ChatRequestEncoder(builder.model, builder.dialect, builder.thinking,
                builder.thinkingBudget, builder.topK);
        this.onRequest = builder.onRequest;
        this.onResponse = builder.onResponse;
        if (builder.client != null) {
            if (builder.endpoint != null || builder.apiKey != null) {
                throw new IllegalArgumentException("Supply either a client or connection settings");
            }
            this.clients = OpenAIClients.borrow(builder.client);
        } else {
            this.clients = OpenAIClients.connect(builder.endpoint, builder.apiKey);
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    protected List<Message> normalizeMessages(List<Message> messages) {
        return MessageNormalizer.normalize(messages, capabilities().supports(MULTIPLE_SYSTEM_MESSAGES));
    }

    private ChatCompletionCreateParams encode(ModelRequest request, boolean streaming) {
        var params = sdk(() -> encoder.encode(request, streaming));
        if (!request.privateContext()) {
            onRequest.accept(request);
        }
        return params;
    }

    @Override
    protected ModelResponse doGenerate(ModelRequest request) {
        var client = clients.client();
        var service = sdk(() -> client.chat().completions());
        var params = encode(request, false);
        request.throwIfCancelled();
        var response = sdk(() -> CompletionDecoder.response(service.create(params), encoder.dialect()));
        request.throwIfCancelled();
        if (!request.privateContext()) {
            onResponse.accept(response);
        }
        return response;
    }

    @Override
    protected ModelResponse doStream(ModelRequest request, Consumer<ModelDelta> listener) {
        var client = clients.client();
        var service = sdk(() -> client.chat().completions());
        var params = encode(request, true);
        var decoder = new CompletionDecoder.Stream(encoder.dialect());
        request.throwIfCancelled();
        try (var stream = new ResponseStream(sdk(() -> service.createStreaming(params)))) {
            var chunks = sdk(() -> stream.raw().stream().iterator());
            while (true) {
                request.throwIfCancelled();
                if (!sdk(chunks::hasNext)) {
                    break;
                }
                var deltas = sdk(() -> decoder.accept(chunks.next()));
                deltas.forEach(listener);
            }
        }
        request.throwIfCancelled();
        var response = sdk(decoder::finish);
        listener.accept(new ModelDelta.Finished(response.stopReason()));
        request.throwIfCancelled();
        if (!request.privateContext()) {
            onResponse.accept(response);
        }
        return response;
    }

    /** Preserve a listener failure even if the SDK also fails while releasing the response. */
    private record ResponseStream(StreamResponse<ChatCompletionChunk> raw) implements AutoCloseable {
        @Override
        public void close() {
            sdk(() -> {
                raw.close();
                return null;
            });
        }
    }

    @Override
    public void close() {
        clients.close();
    }

    public static final class Builder {
        private OpenAIDialect dialect = OpenAIDialect.OPENAI;
        private String endpoint;
        private String apiKey;
        private OpenAIClient client;
        private String model;
        private ModelCapabilities capabilities = ModelCapabilities.unknown(STREAMING, PRIVATE_CONTEXT);
        private Double temperature;
        private Integer maxOutputTokens;
        private Double topP;
        private boolean thinking;
        private Integer thinkingBudget;
        private Integer topK;
        private Consumer<ModelRequest> onRequest = ignored -> {};
        private Consumer<ModelResponse> onResponse = ignored -> {};

        private Builder() {}

        public Builder dialect(OpenAIDialect value) {
            dialect = Objects.requireNonNull(value, "dialect");
            return this;
        }

        public Builder endpoint(String value) {
            endpoint = OpenAIClients.baseUrl(value);
            return this;
        }

        public Builder apiKey(String value) {
            apiKey = OpenAIClients.checkedKey(value);
            return this;
        }

        public Builder client(OpenAIClient value) {
            client = Objects.requireNonNull(value, "client");
            return this;
        }

        public Builder model(String value) {
            model = value;
            return this;
        }

        public Builder capabilities(ModelCapabilities value) {
            capabilities = Objects.requireNonNull(value, "capabilities");
            return this;
        }

        public Builder temperature(double value) {
            temperature = value;
            return this;
        }

        public Builder maxOutputTokens(int value) {
            maxOutputTokens = value;
            return this;
        }

        public Builder topP(double value) {
            topP = value;
            return this;
        }

        public Builder thinking(boolean value) {
            thinking = value;
            return this;
        }

        public Builder thinkingBudget(int value) {
            thinkingBudget = value;
            return this;
        }

        public Builder topK(int value) {
            topK = value;
            return this;
        }

        /** Optional content observer, skipped for private requests. */
        public Builder onRequest(Consumer<ModelRequest> observer) {
            onRequest = Objects.requireNonNull(observer, "observer");
            return this;
        }

        /** Optional content observer, skipped for private requests. */
        public Builder onResponse(Consumer<ModelResponse> observer) {
            onResponse = Objects.requireNonNull(observer, "observer");
            return this;
        }

        public OpenAICompatibleModel build() {
            return new OpenAICompatibleModel(this);
        }
    }
}
