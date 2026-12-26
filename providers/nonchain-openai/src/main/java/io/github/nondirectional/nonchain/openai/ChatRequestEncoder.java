package io.github.nondirectional.nonchain.openai;

import com.openai.core.JsonArray;
import com.openai.core.JsonNull;
import com.openai.core.JsonNumber;
import com.openai.core.JsonObject;
import com.openai.core.JsonValue;
import com.openai.models.FunctionDefinition;
import com.openai.models.FunctionParameters;
import com.openai.models.ResponseFormatJsonSchema;
import com.openai.models.chat.completions.*;
import io.github.nondirectional.nonchain.model.*;

import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

record ChatRequestEncoder(String model, OpenAIDialect dialect, boolean thinking,
                          Integer thinkingBudget, Integer topK) {
    ChatRequestEncoder {
        Objects.requireNonNull(dialect, "dialect");
        if (thinkingBudget != null && (!thinking || thinkingBudget <= 0)) {
            throw new IllegalArgumentException("A positive thinking budget requires thinking to be enabled");
        }
        if (topK != null && (topK <= 0 || dialect != OpenAIDialect.DASHSCOPE)) {
            throw new IllegalArgumentException("topK must be positive and requires DashScope");
        }
    }

    ChatCompletionCreateParams encode(ModelRequest request, boolean streaming) {
        var builder = ChatCompletionCreateParams.builder().model(model);
        for (var message : request.messages()) {
            switch (message.role()) {
                case SYSTEM -> builder.addSystemMessage(message.text());
                case USER -> {
                    if (message.parts().size() == 1 && message.parts().getFirst() instanceof TextPart text) {
                        builder.addUserMessage(text.value());
                    } else {
                        builder.addUserMessageOfArrayOfContentParts(
                                message.parts().stream().map(ChatRequestEncoder::part).toList());
                    }
                }
                case ASSISTANT -> {
                    var assistant = ChatCompletionAssistantMessageParam.builder().content(message.text());
                    for (var call : message.toolCalls()) {
                        assistant.addToolCall(ChatCompletionMessageFunctionToolCall.builder().id(call.id())
                                .function(ChatCompletionMessageFunctionToolCall.Function.builder()
                                        .name(call.name()).arguments(call.arguments()).build()).build());
                    }
                    builder.addMessage(assistant.build());
                }
                case TOOL -> builder.addMessage(ChatCompletionToolMessageParam.builder()
                        .toolCallId(message.toolCallId()).content(message.text()).build());
            }
        }
        for (var tool : request.tools()) {
            var parameters = FunctionParameters.builder();
            tool.parameters().definition().forEach((key, value) ->
                    parameters.putAdditionalProperty(key, schemaValue(value)));
            builder.addFunctionTool(FunctionDefinition.builder().name(tool.name())
                    .description(tool.description()).parameters(parameters.build()).build());
        }
        if (request.outputSchema() != null) {
            var schema = ResponseFormatJsonSchema.JsonSchema.Schema.builder();
            request.outputSchema().definition().forEach((key, value) ->
                    schema.putAdditionalProperty(key, schemaValue(value)));
            builder.responseFormat(ResponseFormatJsonSchema.builder().jsonSchema(
                    ResponseFormatJsonSchema.JsonSchema.builder().name("output")
                            .schema(schema.build()).strict(true).build()).build());
        }
        if (request.temperature() != null) {
            builder.temperature(request.temperature());
        }
        if (request.maxOutputTokens() != null) {
            builder.maxCompletionTokens(request.maxOutputTokens());
        }
        if (request.topP() != null) {
            builder.topP(request.topP());
        }
        if (streaming) {
            builder.streamOptions(ChatCompletionStreamOptions.builder().includeUsage(true).build());
        }
        applyDialect(builder);
        return builder.build();
    }

    /** SDK conversion of a whole Map omits null-valued entries, changing constraints like const: null. */
    private static JsonValue schemaValue(Object value) {
        return switch (value) {
            case null -> JsonNull.of();
            case Map<?, ?> fields -> {
                var object = new LinkedHashMap<String, JsonValue>();
                fields.forEach((key, item) -> object.put((String) key, schemaValue(item)));
                yield JsonObject.of(object);
            }
            case List<?> items -> JsonArray.of(items.stream().map(ChatRequestEncoder::schemaValue).toList());
            case Number number -> JsonNumber.of(number);
            default -> JsonValue.from(value);
        };
    }

    private void applyDialect(ChatCompletionCreateParams.Builder builder) {
        if (dialect == OpenAIDialect.VLLM) {
            builder.putAdditionalBodyProperty("chat_template_kwargs", JsonValue.from(Map.of("enable_thinking", thinking)));
        } else if (thinking || dialect == OpenAIDialect.DASHSCOPE) {
            builder.putAdditionalBodyProperty("enable_thinking", JsonValue.from(thinking));
        }
        if (thinkingBudget != null) {
            String key = dialect == OpenAIDialect.VLLM ? "thinking_token_budget" : "thinking_budget";
            builder.putAdditionalBodyProperty(key, JsonValue.from(thinkingBudget));
        }
        if (topK != null) {
            builder.putAdditionalBodyProperty("top_k", JsonValue.from(topK));
        }
    }

    private static ChatCompletionContentPart part(ContentPart part) {
        return switch (part) {
            case TextPart text -> ChatCompletionContentPart.ofText(
                    ChatCompletionContentPartText.builder().text(text.value()).build());
            case ImagePart image -> image("data:" + image.mediaType() + ";base64,"
                    + Base64.getEncoder().encodeToString(image.bytes()));
            case ImageUrlPart remote -> image(remote.url().toASCIIString());
        };
    }

    private static ChatCompletionContentPart image(String url) {
        return ChatCompletionContentPart.ofImageUrl(ChatCompletionContentPartImage.builder().imageUrl(
                ChatCompletionContentPartImage.ImageUrl.builder().url(url).build()).build());
    }
}
