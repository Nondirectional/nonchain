package io.github.nondirectional.nonchain.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ToolParametersTest {
    private record Point(int x, int y) {}
    private record Input(Point point, Set<String> tags, Map<String, Long> counts, Optional<Integer> code) {}
    private static final String VALUE = """
            {"point":{"x":3,"y":4},"tags":["third","first","third"],"counts":{"a":42}}
            """;

    @Test
    void oneFieldTreeControlsSchemaAndBinding() {
        var binding = ToolParameters.of(Input.class);
        var schema = binding.schema().definition();
        assertEquals("object", schema.get("type"));
        assertEquals(false, schema.get("additionalProperties"));
        assertEquals(List.of("point", "tags", "counts"), schema.get("required"));
        var properties = (Map<?, ?>) schema.get("properties");
        assertEquals(Map.of("type", "array", "items", Map.of("type", "string")), properties.get("tags"));
        assertEquals(Map.of("type", "object", "additionalProperties", Map.of("type", "integer")),
                properties.get("counts"));
        assertEquals(Map.of("anyOf", List.of(Map.of("type", "integer"), Map.of("type", "null"))),
                properties.get("code"));
        var value = binding.parse(VALUE);
        assertEquals(new Point(3, 4), value.point());
        assertEquals(List.of("third", "first"), List.copyOf(value.tags()));
        assertEquals(Map.of("a", 42L), value.counts());
        assertEquals(Optional.empty(), value.code());
        assertThrows(UnsupportedOperationException.class, value.tags()::clear);
        assertThrows(UnsupportedOperationException.class, value.counts()::clear);
        assertThrows(UnsupportedOperationException.class, properties::clear);
    }

    @Test
    void onlyExplicitOptionalFieldsAllowMissingOrNullValues() {
        record Options(Optional<String> text) {}
        var options = ToolParameters.of(Options.class);
        for (var input : Arrays.asList(null, "", "  ", "{}", "{\"text\":null}")) {
            assertEquals(Optional.empty(), options.parse(input).text());
        }
        assertEquals(Optional.of(""), options.parse("{\"text\":\"\"}").text());
        assertThrows(OutputValidationException.class, () -> options.parse("{\"unknown\":null}"));
        assertThrows(OutputValidationException.class, () -> options.parse("{\"text\":true}"));
        assertThrows(OutputValidationException.class, () -> options.parse("null"));
        assertThrows(OutputValidationException.class, () -> ToolParameters.of(Point.class).parse(""));
        assertThrows(OutputValidationException.class, () -> ToolParameters.of(Input.class).parse(
                VALUE.replace("\"a\":42", "\"a\":null")));
    }

    @Test
    void dynamicObjectsCannotDirectTypeLookupAndRetainNativeJsonValues() {
        record Bag(Map<String, Object> items) {}
        var value = ToolParameters.of(Bag.class).parse("""
                {"items":{"@class":"ignored","decimal":1.25,"nothing":null,"list":[true,null,{"n":9}]}}
                """);
        assertEquals("ignored", value.items().get("@class"));
        assertEquals(new BigDecimal("1.25"), value.items().get("decimal"));
        assertTrue(value.items().containsKey("nothing"));
        var list = (List<?>) value.items().get("list");
        assertEquals(Arrays.asList(true, null, Map.of("n", BigInteger.valueOf(9))), list);
        assertThrows(UnsupportedOperationException.class, list::clear);
        assertThrows(UnsupportedOperationException.class, ((Map<?, ?>) list.getLast())::clear);
        assertThrows(UnsupportedOperationException.class, value.items()::clear);
    }

    @Test
    void malformedOrMismatchedArgumentsExposeNoValuesOrDynamicKeys() {
        var tool = ToolParameters.of(Input.class);
        for (var input : List.of("{\"secret\":", VALUE + "{}", "{\"secret\":1,\"secret\":2}")) {
            var ex = assertThrows(OutputParseException.class, () -> tool.parse(input));
            assertNull(ex.getCause());
            assertFalse(ex.toString().contains("secret"));
        }
        for (var input : List.of("[]", VALUE.replace("\"a\":42", "\"secret\":1.5"),
                VALUE.replace("\"a\":42", "\"secret\":9223372036854775808"),
                VALUE.replace("\"counts\":", "\"secret\":true,\"counts\":"))) {
            var ex = assertThrows(OutputValidationException.class, () -> tool.parse(input));
            assertNull(ex.getCause());
            assertFalse(ex.toString().contains("secret"));
        }
    }

    @Test
    void toolSpecificTypesDoNotRelaxModelOutputOrPermitRawAndRecursiveTypes() {
        record BadKey(Map<Integer, String> values) {}
        record Open(Object value) {}
        record Nested(Optional<Optional<String>> value) {}
        record Recursive(Map<String, Recursive> children) {}
        record Wild(Set<?> elements) {}
        for (var unsupported : List.of(BadKey.class, Open.class, Nested.class, Recursive.class, Wild.class)) {
            assertThrows(IllegalArgumentException.class, () -> ToolParameters.of(unsupported));
        }
        record Tags(Set<String> tags) {}
        record Options(Optional<Boolean> flag) {}
        record Bag(Map<String, Object> attributes) {}
        for (var input : List.of(Tags.class, Options.class, Bag.class)) {
            assertDoesNotThrow(() -> ToolParameters.of(input));
            assertThrows(IllegalArgumentException.class, () -> StructuredOutput.of(input));
        }
    }

    @Test
    void concurrentParsesNeverShareArraysOrNestedCollections() throws Exception {
        record Numbers(List<Integer>[] rows, int[] values) {}
        var input = ToolParameters.of(Numbers.class);
        var pool = Executors.newVirtualThreadPerTaskExecutor();
        try {
            List<Future<Numbers>> tasks = IntStream.range(0, 100).mapToObj(i -> pool.submit(
                    () -> input.parse("{\"rows\":[[" + i + "]],\"values\":[1,2]}"))).toList();
            for (int i = 0; i < tasks.size(); i++) {
                var parsed = tasks.get(i).get(10, TimeUnit.SECONDS);
                assertEquals(List.of(i), parsed.rows()[0]);
                assertThrows(UnsupportedOperationException.class, parsed.rows()[0]::clear);
                assertArrayEquals(new int[]{1, 2}, parsed.values());
                parsed.values()[0] = -1;
            }
        } finally {
            pool.shutdownNow();
        }
    }

    @Test
    void setDeduplicationDoesNotExposeExceptionsFromHostRecords() {
        record HashItem(String value) {
            @Override
            public int hashCode() {
                return Integer.parseInt(value);
            }
        }
        record EqualItem(String value) {
            @Override
            public int hashCode() {
                return 1;
            }

            @Override
            public boolean equals(Object other) {
                throw new AssertionError(value);
            }
        }
        record HashInput(Set<HashItem> items) {}
        record EqualInput(Set<EqualItem> items) {}
        for (var type : List.of(HashInput.class, EqualInput.class)) {
            var parameters = ToolParameters.of(type);
            var failure = assertThrows(OutputValidationException.class, () -> parameters.parse("""
                    {"items":[{"value":"1"},{"value":"private-data"}]}
                    """));
            assertEquals("$.items", failure.path());
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains("private-data"));
        }
    }

    @Test
    void authorizedNumbersAreExactAndTheOriginalParserStillEnforcesItsLimit() {
        record Numbers(BigDecimal amount, float percent, double ratio, long count) {}
        var parameters = ToolParameters.of(Numbers.class);
        var amount = new BigDecimal("1".repeat(997) + "e10");
        var actual = parameters.values(new Numbers(amount, 0.1f, 0.2, Long.MAX_VALUE));
        assertEquals(Map.of("amount", amount, "percent", new BigDecimal("0.1"), "ratio", new BigDecimal("0.2"),
                "count", BigInteger.valueOf(Long.MAX_VALUE)), actual);
        assertThrows(OutputParseException.class, () -> ToolArguments.parse("{\"amount\":" + "1".repeat(1001) + "}"));
        assertThrows(OutputValidationException.class, () -> parameters.values(
                new Numbers(amount, Float.NaN, 0.2, Long.MAX_VALUE)));
    }

    @Test
    void exactProjectionRetainsSignedZerosAndTheDecimalProjectionStaysCompatible() {
        record Prices(float rate, double[] values) {}
        var binding = ToolParameters.of(Prices.class);
        var input = new Prices(-0.0f, new double[]{0.0d, -0.0d});
        var exact = binding.exactValues(input);
        var decimal = binding.values(input);
        input.values()[1] = 3.0d;
        assertEquals(-0.0f, exact.get("rate"));
        assertEquals(List.of(0.0d, -0.0d), exact.get("values"));
        assertEquals(new BigDecimal("0.0"), decimal.get("rate"));
        assertEquals(List.of(new BigDecimal("0.0"), new BigDecimal("0.0")), decimal.get("values"));
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) exact.get("values")).clear());
        assertThrows(OutputValidationException.class,
                () -> binding.exactValues(new Prices(0, new double[]{Double.POSITIVE_INFINITY})));
    }

    @Test
    void theAuthorizationViewAndBindingShareOneParsedObjectWithoutSharingMutableContainers() {
        record Read(Map<String, Object> data, int[] ids) {}
        var args = ToolArguments.parse("""
                {"userId":"forged","ids":[1,2],"data":{"userId":"business","items":[1,null,1.50]}}
                """);
        var filtered = args.without(Set.of("userId"));
        assertEquals("forged", args.values().get("userId"));
        assertFalse(filtered.values().containsKey("userId"));
        assertFalse(args.toString().contains("forged"));
        var data = (Map<?, ?>) filtered.values().get("data");
        assertEquals("business", data.get("userId"));
        assertEquals(Arrays.asList(BigInteger.ONE, null, new BigDecimal("1.50")), data.get("items"));
        assertThrows(UnsupportedOperationException.class, data::clear);
        assertThrows(UnsupportedOperationException.class, ((List<?>) data.get("items"))::clear);
        assertThrows(UnsupportedOperationException.class, filtered.values()::clear);
        var binding = ToolParameters.of(Read.class);
        assertThrows(OutputValidationException.class, () -> binding.bind(args));
        var value = binding.bind(filtered);
        assertEquals(data, value.data());
        var actual = binding.values(value);
        assertEquals(filtered.values(), actual);
        assertThrows(UnsupportedOperationException.class, actual::clear);
        assertThrows(UnsupportedOperationException.class, ((List<?>) actual.get("ids"))::clear);
        assertThrows(UnsupportedOperationException.class, ((Map<?, ?>) actual.get("data"))::clear);
        value.ids()[0] = 9;
        assertEquals(List.of(BigInteger.ONE, BigInteger.TWO), actual.get("ids"));
        assertArrayEquals(new int[]{1, 2}, binding.bind(filtered).ids());
        assertEquals(List.of(BigInteger.ONE, BigInteger.TWO), filtered.values().get("ids"));
    }
}
