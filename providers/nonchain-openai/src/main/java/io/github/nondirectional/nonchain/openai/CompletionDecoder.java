package io.github.nondirectional.nonchain.openai;

import com.openai.core.JsonString;
import com.openai.core.JsonValue;
import com.openai.models.chat.completions.ChatCompletion;
import com.openai.models.chat.completions.ChatCompletionChunk;
import com.openai.models.completions.CompletionUsage;
import io.github.nondirectional.nonchain.model.ModelDelta;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.TokenUsage;
import io.github.nondirectional.nonchain.model.ToolCall;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;

final class CompletionDecoder {
    private CompletionDecoder() {}

    static ModelResponse response(ChatCompletion completion, OpenAIDialect dialect) {
        var choice = completion.choices().stream().filter(c -> c.index() == 0)
                .reduce((a, b) -> { throw ProviderException.protocol(); })
                .orElseThrow(ProviderException::protocol);
        var message = choice.message();
        var calls = new ArrayList<ToolCall>();
        for (var raw : message.toolCalls().orElse(List.of())) {
            var tool = raw.asFunction();
            calls.add(new ToolCall(tool.id(), tool.function().name(), tool.function().arguments()));
        }
        return new ModelResponse(message.content().orElse(""), thinking(message._additionalProperties(), dialect),
                calls, reason(choice.finishReason().asString()), completion.usage().map(CompletionDecoder::usage));
    }

    private static String thinking(Map<String, JsonValue> fields, OpenAIDialect dialect) {
        var value = fields.get(dialect.thinkingField());
        return value instanceof JsonString text ? text.value() : "";
    }

    private static TokenUsage usage(CompletionUsage usage) {
        return new TokenUsage(usage.promptTokens(), usage.completionTokens());
    }

    private static StopReason reason(String reason) {
        return switch (reason) {
            case "stop" -> StopReason.STOP;
            case "tool_calls" -> StopReason.TOOL_CALLS;
            case "length" -> StopReason.LENGTH;
            case "content_filter" -> StopReason.CONTENT_FILTER;
            default -> StopReason.OTHER;
        };
    }

    /** One accumulator per call. A final usage-only chunk can follow the finish reason. */
    static final class Stream {
        private final OpenAIDialect dialect;
        private final StringBuilder text = new StringBuilder();
        private final StringBuilder thinking = new StringBuilder();
        private final Map<Integer, PendingTool> tools = new TreeMap<>();
        private TokenUsage usage;
        private StopReason reason;

        Stream(OpenAIDialect dialect) {
            this.dialect = dialect;
        }

        List<ModelDelta> accept(ChatCompletionChunk chunk) {
            chunk.usage().ifPresent(value -> usage = usage(value));
            var deltas = new ArrayList<ModelDelta>();
            boolean seen = false;
            for (var choice : chunk.choices()) {
                if (choice.index() != 0) {
                    continue;
                }
                if (seen || reason != null) {
                    throw ProviderException.protocol();
                }
                seen = true;
                var delta = choice.delta();
                var content = delta.content().orElse("");
                var thought = thinking(delta._additionalProperties(), dialect);
                text.append(content);
                thinking.append(thought);
                var parts = new ArrayList<ModelDelta.ToolFragment>();
                for (var tool : delta.toolCalls().orElse(List.of())) {
                    if (tool.type().isPresent() && !"function".equals(tool.type().get().asString())) {
                        throw ProviderException.protocol();
                    }
                    var part = new ModelDelta.ToolFragment(Math.toIntExact(tool.index()), tool.id().orElse(null),
                            tool.function().flatMap(f -> f.name()).orElse(null),
                            tool.function().flatMap(f -> f.arguments()).orElse(null));
                    tools.computeIfAbsent(part.index(), ignored -> new PendingTool()).append(part);
                    parts.add(part);
                }
                deltas.addAll(ModelDelta.split(content, thought, parts, null));
                reason = choice.finishReason().map(r -> reason(r.asString())).orElse(null);
            }
            return deltas;
        }

        ModelResponse finish() {
            if (reason == null) {
                throw ProviderException.protocol();
            }
            var calls = new ArrayList<ToolCall>();
            for (var entry : tools.entrySet()) {
                if (entry.getKey() != calls.size()) {
                    throw ProviderException.protocol();
                }
                calls.add(entry.getValue().finish());
            }
            return new ModelResponse(text.toString(), thinking.toString(), calls, reason, Optional.ofNullable(usage));
        }
    }

    private static final class PendingTool {
        private String id;
        private String name;
        private StringBuilder arguments;

        void append(ModelDelta.ToolFragment part) {
            id = merge(id, part.id());
            name = merge(name, part.name());
            if (part.argumentsDelta() != null) {
                if (arguments == null) {
                    arguments = new StringBuilder();
                }
                arguments.append(part.argumentsDelta());
            }
        }

        private static String merge(String current, String next) {
            if (next == null || next.isBlank()) {
                return current;
            }
            if (current != null && !current.equals(next)) {
                throw ProviderException.protocol();
            }
            return next;
        }

        ToolCall finish() {
            if (arguments == null) {
                throw ProviderException.protocol();
            }
            return new ToolCall(id, name, arguments.toString());
        }
    }
}
