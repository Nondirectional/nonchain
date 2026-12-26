package io.github.nondirectional.nonchain.agent;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonGenerator;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Strict JSON primitives shared by the persistence codecs. Each codec checks its own envelope. */
final class StoredJson {
    static final int MAX_NAME_LENGTH = 50_000;
    static final int MAX_STRING_LENGTH = 20_000_000;
    // The largest supported envelope adds four levels above the trace attribute root.
    private static final int MAX_DEPTH = TraceValues.MAX_DEPTH + 4;

    private static final JsonFactory JSON = JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder()
                    .maxNameLength(MAX_NAME_LENGTH)
                    .maxStringLength(MAX_STRING_LENGTH)
                    .maxNestingDepth(MAX_DEPTH + 1)
                    .build())
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
            .build();

    private StoredJson() {}

    static String write(Object value) {
        // Generate UTF-8 directly so isolated UTF-16 surrogates are escaped before persistence.
        var buffer = new ByteArrayOutputStream();
        try (var generator = JSON.createGenerator(buffer)) {
            write(generator, value);
        } catch (IOException invalid) {
            throw invalid();
        }
        return buffer.toString(StandardCharsets.UTF_8);
    }

    private static void write(JsonGenerator generator, Object value) throws IOException {
        switch (value) {
            case null -> generator.writeNull();
            case String s -> generator.writeString(check(s));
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

    static Object read(String json) throws IOException {
        try (var parser = JSON.createParser(json)) {
            var value = read(parser, parser.nextToken(), 0);
            if (parser.nextToken() != null) {
                throw invalid();
            }
            return value;
        }
    }

    private static Object read(JsonParser parser, JsonToken token, int depth) throws IOException {
        if (depth > MAX_DEPTH || token == null) {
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
            case VALUE_STRING -> check(parser.getText());
            case VALUE_NUMBER_INT -> parser.getLongValue();
            case VALUE_NUMBER_FLOAT -> parser.getDoubleValue();
            default -> throw invalid();
        };
    }

    private static String check(String value) {
        if (value.length() > MAX_STRING_LENGTH) {
            throw invalid();
        }
        return value;
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid stored JSON");
    }
}
