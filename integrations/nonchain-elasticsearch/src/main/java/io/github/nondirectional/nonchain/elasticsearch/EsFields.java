package io.github.nondirectional.nonchain.elasticsearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.util.LinkedHashMap;
import java.util.Map;

import static io.github.nondirectional.nonchain.elasticsearch.ElasticsearchException.require;
import static io.github.nondirectional.nonchain.elasticsearch.EsTransport.JSON;

/** Each nested attribute has a literal key, a typed search value and, for numbers, a lossless original. */
final class EsFields {
    private EsFields() {}

    static String keyword(String text) {
        if (text.getBytes(StandardCharsets.UTF_8).length > 32766) {
            throw new IllegalArgumentException("A keyword exceeds the index term limit");
        }
        return text;
    }

    static ArrayNode encode(Map<String, Object> metadata) {
        var fields = JSON.createArrayNode();
        for (var entry : metadata.entrySet()) {
            var property = fields.addObject().put("k", keyword(entry.getKey()));
            var value = entry.getValue();
            if (value instanceof String text) {
                property.put("s", keyword(text));
            } else if (value instanceof Boolean flag) {
                property.put("b", flag);
            } else {
                String kind = value instanceof Integer ? "i" : value instanceof Long ? "l" : "d";
                property.put("n", numericKey((Number) value)).put("literal", kind + value);
            }
        }
        return fields;
    }

    /**
     * Lexicographic order of canonical decimals. A finite Double needs at most 17 significant
     * decimal digits and a long at most 19. The biased exponent fits three digits for both.
     * Reversing all digits for negatives makes larger magnitudes sort first.
     */
    static String numericKey(Number number) {
        var decimal = new BigDecimal(number.toString()).stripTrailingZeros();
        if (decimal.signum() == 0) {
            return "1";
        }
        int exponent = decimal.precision() - decimal.scale() - 1;
        String digits = decimal.unscaledValue().abs().toString();
        String body = Integer.toString(1400 + exponent).substring(1) + digits + "0".repeat(19 - digits.length());
        if (decimal.signum() > 0) {
            return "2" + body;
        }
        var key = new StringBuilder("0");
        for (int i = 0; i < body.length(); i++) {
            key.append((char) ('9' - (body.charAt(i) - '0')));
        }
        return key.toString();
    }

    static Map<String, Object> decode(JsonNode fields) {
        require(fields.isArray());
        var result = new LinkedHashMap<String, Object>();
        for (var field : fields) {
            require(field instanceof ObjectNode && field.path("k").isTextual());
            String key = field.path("k").textValue();
            Object value;
            if (field.path("s").isTextual()) {
                require(field.size() == 2);
                value = field.path("s").textValue();
            } else if (field.path("b").isBoolean()) {
                require(field.size() == 2);
                value = field.path("b").booleanValue();
            } else {
                require(field.size() == 3 && field.path("literal").isTextual());
                String literal = field.path("literal").textValue();
                require(literal.length() >= 2 && literal.length() <= 32);
                String raw = literal.substring(1);
                Number number = switch (literal.charAt(0)) {
                    case 'i' -> Integer.valueOf(raw);
                    case 'l' -> Long.valueOf(raw);
                    case 'd' -> Double.valueOf(raw);
                    default -> throw ElasticsearchException.malformed();
                };
                require(raw.equals(number.toString()) && Double.isFinite(number.doubleValue())
                        && numericKey(number).equals(field.path("n").textValue()));
                value = number;
            }
            require(result.putIfAbsent(key, value) == null);
        }
        return result;
    }
}
