package io.github.nondirectional.nonchain.model;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.JsonParser;
import com.fasterxml.jackson.core.JsonToken;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.core.StreamReadFeature;

import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;

/** Parse the entire document before calling any host constructor or checking field types. */
final class OutputJson {
    static final int MAX_NESTING_DEPTH = 128;

    private static final JsonFactory FACTORY = JsonFactory.builder()
            .disable(JsonFactory.Feature.INTERN_FIELD_NAMES)
            .disable(JsonFactory.Feature.CANONICALIZE_FIELD_NAMES)
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .streamReadConstraints(StreamReadConstraints.builder().maxNestingDepth(MAX_NESTING_DEPTH).build())
            .build();

    private OutputJson() {}

    /** Defer range and precision checks until we know the target field and its path. */
    record Numeric(String text, boolean integral) {
        @Override
        public String toString() {
            return "Numeric[redacted]";
        }
    }

    static Object read(String json) {
        try (var parser = FACTORY.createParser(json)) {
            var value = readValue(parser, parser.nextToken());
            if (parser.nextToken() != null) {
                throw new OutputParseException();
            }
            return value;
        } catch (IOException malformed) {
            throw new OutputParseException();
        }
    }

    private static Object readValue(JsonParser parser, JsonToken token) throws IOException {
        return switch (token) {
            case START_OBJECT -> {
                var object = new LinkedHashMap<String, Object>();
                while (parser.nextToken() != JsonToken.END_OBJECT) {
                    if (parser.currentToken() != JsonToken.FIELD_NAME) {
                        throw new OutputParseException();
                    }
                    object.put(parser.currentName(), readValue(parser, parser.nextToken()));
                }
                yield object;
            }
            case START_ARRAY -> {
                var items = new ArrayList<>();
                JsonToken next;
                while ((next = parser.nextToken()) != JsonToken.END_ARRAY) {
                    items.add(readValue(parser, next));
                }
                yield items;
            }
            case VALUE_NUMBER_INT, VALUE_NUMBER_FLOAT -> new Numeric(parser.getText(), token == JsonToken.VALUE_NUMBER_INT);
            case VALUE_STRING -> parser.getText();
            case VALUE_TRUE -> Boolean.TRUE;
            case VALUE_FALSE -> Boolean.FALSE;
            case VALUE_NULL -> null;
            case null, default -> throw new OutputParseException();
        };
    }
}
