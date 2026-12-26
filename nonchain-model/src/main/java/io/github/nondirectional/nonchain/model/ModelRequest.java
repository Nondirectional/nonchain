package io.github.nondirectional.nonchain.model;

import io.github.nondirectional.nonchain.core.CancellationToken;

import java.util.HashSet;
import java.util.List;
import java.util.Objects;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;

/**
 * Immutable input for one model call. Null options inherit the shared defaults.
 * Only the cancellation signal is live. The caller retains ownership of that signal.
 */
public record ModelRequest(List<Message> messages, List<ToolSchema> tools, Double temperature,
                           Integer maxOutputTokens, Double topP, JsonSchema outputSchema,
                           boolean privateContext, CancellationToken cancellation) {
    public ModelRequest {
        messages = List.copyOf(messages);
        tools = List.copyOf(tools);
        Objects.requireNonNull(cancellation, "cancellation");
        if (messages.isEmpty()) {
            throw new IllegalArgumentException("At least one message is required");
        }
        var names = new HashSet<String>();
        for (var tool : tools) {
            if (!names.add(tool.name())) {
                throw new IllegalArgumentException("Duplicate tool name");
            }
        }
        ModelConfig.checkSampling(temperature, topP);
        if (maxOutputTokens != null && maxOutputTokens <= 0) {
            throw new IllegalArgumentException("maxOutputTokens must be positive");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    public static ModelRequest user(String input) {
        return builder().messages(List.of(Message.user(input))).build();
    }

    /** Check the current signal, including changes made while preparing a provider request. */
    public void throwIfCancelled() {
        cancellation.throwIfCancelled();
    }

    public Builder toBuilder() {
        return builder().messages(messages).tools(tools).temperature(temperature)
                .maxOutputTokens(maxOutputTokens).topP(topP).outputSchema(outputSchema)
                .privateContext(privateContext).cancellation(cancellation);
    }

    /** Validate features and merge defaults without modifying either source. */
    public ModelRequest resolve(ModelConfig config) {
        var capabilities = config.capabilities();
        if (privateContext) {
            capabilities.require(PRIVATE_CONTEXT);
        }
        if (outputSchema != null) {
            capabilities.require(STRUCTURED_OUTPUT);
        }
        if (!tools.isEmpty() || messages.stream().anyMatch(m ->
                !m.toolCalls().isEmpty() || m.role() == Message.Role.TOOL)) {
            capabilities.require(TOOLS);
        }
        if (messages.stream().flatMap(m -> m.parts().stream()).anyMatch(p -> !(p instanceof TextPart))) {
            capabilities.require(IMAGES);
        }
        capabilities.checkOutputLimit(maxOutputTokens);
        return new ModelRequest(messages, tools,
                temperature != null ? temperature : config.temperature(),
                maxOutputTokens != null ? maxOutputTokens : config.maxOutputTokens(),
                topP != null ? topP : config.topP(), outputSchema, privateContext, cancellation);
    }

    @Override
    public String toString() {
        return "ModelRequest[messages=" + messages.size() + ", tools=" + tools.size()
                + ", privateContext=" + privateContext + "]";
    }

    public static final class Builder {
        private List<Message> messages = List.of();
        private List<ToolSchema> tools = List.of();
        private Double temperature;
        private Integer maxOutputTokens;
        private Double topP;
        private JsonSchema outputSchema;
        private boolean privateContext;
        private CancellationToken cancellation = CancellationToken.NONE;

        private Builder() {}

        public Builder messages(List<Message> value) {
            messages = value;
            return this;
        }

        public Builder tools(List<ToolSchema> value) {
            tools = value;
            return this;
        }

        public Builder temperature(Double value) {
            temperature = value;
            return this;
        }

        public Builder maxOutputTokens(Integer value) {
            maxOutputTokens = value;
            return this;
        }

        public Builder topP(Double value) {
            topP = value;
            return this;
        }

        public Builder outputSchema(JsonSchema value) {
            outputSchema = value;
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

        public ModelRequest build() {
            return new ModelRequest(messages, tools, temperature, maxOutputTokens, topP,
                    outputSchema, privateContext, cancellation);
        }
    }
}
