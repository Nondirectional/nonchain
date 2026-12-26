package io.github.nondirectional.nonchain.agent;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.TokenUsage;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.Set;

/** Versioned persistence format for sanitized traces. Parse errors do not retain raw input. */
public final class TraceCodec {
    private static final JsonFactory JSON = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder()
                    .maxNameLength(TraceValues.MAX_NAME_LENGTH)
                    .maxStringLength(TraceValues.MAX_STRING_LENGTH)
                    .maxNestingDepth(TraceValues.MAX_DEPTH + 5)
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
            .build();

    private TraceCodec() {}

    public static String encode(RunTrace trace) {
        var data = new LinkedHashMap<String, Object>();
        data.put("version", 1);
        data.put("runId", trace.runId().toString());
        data.put("status", trace.status().name());
        data.put("completedSteps", trace.completedSteps());
        data.put("contextWindow", trace.contextWindow().isPresent() ? trace.contextWindow().getAsLong() : null);
        data.put("usage", trace.usage().map(u -> List.of(u.inputTokens(), u.outputTokens())).orElse(null));
        data.put("failure", trace.failure().map(Enum::name).orElse(null));
        data.put("spans", trace.spans().stream().map(TraceCodec::span).toList());
        return write(data);
    }

    private static Map<String, Object> span(TraceSpan span) {
        var data = new LinkedHashMap<String, Object>();
        data.put("id", span.id());
        data.put("parent", span.parentId());
        data.put("kind", span.kind().name());
        data.put("step", span.step());
        data.put("position", span.position());
        data.put("outcome", span.outcome().name());
        data.put("startedAtMillis", span.startedAtMillis());
        data.put("durationNanos", span.durationNanos());
        data.put("attributes", span.attributes());
        return data;
    }

    public static RunTrace decode(String json) {
        try {
            var data = object(read(json), "version", "runId", "status", "completedSteps",
                    "contextWindow", "usage", "failure", "spans");
            if (number(data, "version") != 1) {
                throw invalid();
            }
            var usage = Optional.<TokenUsage>empty();
            if (data.get("usage") != null) {
                var values = (List<?>) data.get("usage");
                if (values.size() != 2) {
                    throw invalid();
                }
                usage = Optional.of(new TokenUsage((Long) values.get(0), (Long) values.get(1)));
            }
            var window = data.get("contextWindow") == null ? OptionalLong.empty()
                    : OptionalLong.of(number(data, "contextWindow"));
            var failure = Optional.ofNullable((String) data.get("failure")).map(RunFailure::valueOf);
            var spans = ((List<?>) data.get("spans")).stream().map(TraceCodec::parseSpan).toList();
            return new RunTrace(RunId.parse((String) data.get("runId")),
                    RunStatus.valueOf((String) data.get("status")), integer(data, "completedSteps"),
                    window, usage, failure, spans);
        } catch (RuntimeException | IOException invalid) {
            throw invalid();
        }
    }

    private static TraceSpan parseSpan(Object value) {
        var data = object(value, "id", "parent", "kind", "step", "position", "outcome",
                "startedAtMillis", "durationNanos", "attributes");
        return new TraceSpan(number(data, "id"), number(data, "parent"),
                TraceSpan.Kind.valueOf((String) data.get("kind")), integer(data, "step"), integer(data, "position"),
                TraceSpan.Outcome.valueOf((String) data.get("outcome")), number(data, "startedAtMillis"),
                number(data, "durationNanos"), TraceValues.freeze((Map<?, ?>) data.get("attributes")));
    }

    private static Map<?, ?> object(Object value, String... keys) {
        if (!(value instanceof Map<?, ?> map) || !map.keySet().equals(Set.of(keys))) {
            throw invalid();
        }
        return map;
    }

    private static long number(Map<?, ?> data, String key) {
        return (Long) data.get(key);
    }

    private static int integer(Map<?, ?> data, String key) {
        return Math.toIntExact(number(data, key));
    }

    public static String encodeAttributes(Map<String, ?> attributes) {
        return write(TraceValues.freeze(attributes));
    }

    public static Map<String, Object> decodeAttributes(String json) {
        if (json == null || json.isBlank()) {
            return Map.of();
        }
        try {
            return TraceValues.freeze((Map<?, ?>) read(json));
        } catch (RuntimeException | IOException invalid) {
            throw invalid();
        }
    }

    private static String write(Object value) {
        var buffer = new StringWriter();
        try (var generator = JSON.createGenerator(buffer)) {
            write(generator, value);
        } catch (IOException invalid) {
            throw invalid();
        }
        return buffer.toString();
    }

    private static void write(JsonGenerator generator, Object value) throws IOException {
        switch (value) {
            case null -> generator.writeNull();
            case String s -> generator.writeString(s);
            case Boolean b -> generator.writeBoolean(b);
            case Integer i -> generator.writeNumber(i);
            case Long n -> generator.writeNumber(n);
            case Double d -> generator.writeNumber(d);
            case Map<?, ?> map -> {
                generator.writeStartObject();
                for (var entry : map.entrySet()) {
                    generator.writeFieldName((String) entry.getKey());
                    write(generator, entry.getValue());
                }
                generator.writeEndObject();
            }
            case List<?> list -> {
                generator.writeStartArray();
                for (var item : list) {
                    write(generator, item);
                }
                generator.writeEndArray();
            }
            default -> throw invalid();
        }
    }

    private static Object read(String json) throws IOException {
        try (var parser = JSON.createParser(json)) {
            var value = read(parser, parser.nextToken(), 0);
            if (parser.nextToken() != null) {
                throw invalid();
            }
            return value;
        }
    }

    private static Object read(JsonParser parser, JsonToken token, int depth) throws IOException {
        // The trace envelope adds four levels above the attribute root.
        if (depth > TraceValues.MAX_DEPTH + 4 || token == null) {
            throw invalid();
        }
        return switch (token) {
            case START_OBJECT -> {
                var result = new LinkedHashMap<String, Object>();
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    if (parser.currentToken() != JsonToken.FIELD_NAME) {
                        throw invalid();
                    }
                    var name = parser.currentName();
                    result.put(name, read(parser, parser.nextToken(), depth + 1));
                }
                yield result;
            }
            case START_ARRAY -> {
                var result = new ArrayList<>();
                JsonToken next;
                while ((next = parser.nextToken()) != JsonToken.END_ARRAY) {
                    result.add(read(parser, next, depth + 1));
                }
                yield result;
            }
            case VALUE_NULL -> null;
            case VALUE_TRUE -> true;
            case VALUE_FALSE -> false;
            case VALUE_STRING -> parser.getText();
            case VALUE_NUMBER_INT -> parser.getLongValue();
            case VALUE_NUMBER_FLOAT -> parser.getDoubleValue();
            default -> throw invalid();
        };
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid trace data");
    }
}
