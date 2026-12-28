package io.github.nondirectional.nonchain.model;

import org.junit.jupiter.api.Test;

import java.lang.reflect.Array;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class StructuredOutputTest {
    private record Person(String name, int age) {}
    private enum Kind { WORK, HOME }
    private record Directory(List<Person> members, Kind kind, boolean active, int[] codes) {}
    private static final StructuredOutput<Person> PERSON = StructuredOutput.of(Person.class);
    private static final String VALID = "{\"name\":\"张三\",\"age\":28}";

    @Test
    void rejectsShapesDeeperThanTheInspectorLimit() {
        var limit = Array.newInstance(String.class, new int[48]).getClass();
        var excess = limit.arrayType();
        assertDoesNotThrow(() -> OutputShape.describe(limit));
        assertEquals("Structured output type is too complex", assertThrows(IllegalArgumentException.class,
                () -> OutputShape.describe(excess)).getMessage());
    }

    @Test
    void rejectsShallowAcyclicShapesWithTooManyExpandedNodes() {
        record Row(int a, int b, int c, int d, int e, int f, int g, int h) {}
        record Table(Row a, Row b, Row c, Row d, Row e, Row f, Row g, Row h) {}
        record Section(Table a, Table b, Table c, Table d, Table e, Table f, Table g, Table h) {}
        record Page(Section a, Section b, Section c, Section d, Section e, Section f, Section g) {}
        record Book(Section a, Section b, Section c, Section d, Section e, Section f, Section g, Section h) {}
        assertDoesNotThrow(() -> OutputShape.describe(Page.class));
        assertEquals("Structured output type is too complex", assertThrows(IllegalArgumentException.class,
                () -> OutputShape.describe(Book.class)).getMessage());
    }

    @Test
    void mapsDeclaredNamesInAnyOrderAndUnescapesStrings() {
        assertEquals(new Person("张三", 28), PERSON.parse(VALID));
        assertEquals(new Person("a\nb\"c", -1), PERSON.parse(" { \"age\": -1, \"name\": \"a\\nb\\\"c\" } \n"));
        var entry = StructuredOutput.of(Directory.class).parse("""
                {"active":true,"codes":[1,2,3],"kind":"WORK","members":[{"name":"安","age":17}]}
                """);
        assertEquals(List.of(new Person("安", 17)), entry.members());
        assertTrue(entry.active());
        assertEquals(Kind.WORK, entry.kind());
        assertArrayEquals(new int[]{1, 2, 3}, entry.codes());
        assertThrows(UnsupportedOperationException.class, entry.members()::clear);
    }

    @Test
    void validatesGenericArrayComponentsBeforeAllocatingTheirErasedArrays() {
        record Matrix(List<Integer>[] rows) {}
        var output = StructuredOutput.of(Matrix.class);
        var fields = (Map<?, ?>) output.schema().definition().get("properties");
        assertEquals(Map.of("type", "array", "items",
                Map.of("type", "array", "items", Map.of("type", "integer"))), fields.get("rows"));
        var rows = output.parse("{\"rows\":[[1,2],[3]]}").rows();
        assertEquals(List[].class, rows.getClass());
        assertEquals(List.of(1, 2), rows[0]);
        assertEquals(List.of(3), rows[1]);
        assertThrows(UnsupportedOperationException.class, rows[1]::clear);
        invalid(output, "{\"rows\":[[1],[\"3\"]]}", "$.rows[1][0]");

        record Tensor(List<List<Person>[][]> batches) {}
        var tensor = StructuredOutput.of(Tensor.class);
        String value = "{\"batches\":[[[[" + VALID + "]]]]}";
        assertEquals(new Person("张三", 28), tensor.parse(value).batches().getFirst()[0][0].getFirst());
        invalid(tensor, value.replace("28", "false"), "$.batches[0][0][0][0].age");
    }

    @Test
    void rejectsInvalidSyntaxDuplicateKeysAndTrailingValuesBeforeBinding() {
        for (String invalid : List.of("", "  ", VALID.substring(0, VALID.length() - 1), VALID + VALID,
                "private-syntax", VALID + " trailing", "/* data */" + VALID, "[1,]", "{\"age\":\"x\"",
                "{\"name\":\"a\",\"age\":1,\"age\":2}", "{\"a\":{\"x\":0,\"x\":1}}",
                "{\"name\":\"a\",\"age\":NaN}", "[".repeat(150) + "]".repeat(150))) {
            assertSafe(assertThrows(OutputParseException.class, () -> PERSON.parse(invalid)));
        }
        record Counted(int age) {
            static final AtomicInteger COUNT = new AtomicInteger();
            Counted {
                COUNT.incrementAndGet();
            }
        }
        var counted = StructuredOutput.of(Counted.class);
        assertThrows(OutputParseException.class, () -> counted.parse("{\"age\":9} []"));
        assertEquals(0, Counted.COUNT.get());
    }

    @Test
    void rejectsUnknownOrMissingFieldsNullValuesAndNumericCoercionAtTheirPaths() {
        for (var bad : List.of("\"二十八\"", "\"28\"", "true", "null", "28.5", "28.0", "[]", "{}",
                "2147483648", "-2147483649", "1e-1")) {
            invalid(PERSON, "{\"name\":\"a\",\"age\":" + bad + "}", "$.age");
        }
        invalid(PERSON, "{\"name\":\"a\"}", "$.age");
        invalid(PERSON, "{\"age\":4}", "$.name");
        invalid(PERSON, "{\"name\":1,\"age\":4}", "$.name");
        invalid(PERSON, "{\"name\":\"a\",\"age\":1,\"private-field\":null}", "$");
        for (var root : List.of("null", "true", "[]", "\"string\"", "27")) {
            invalid(PERSON, root, "$");
        }
    }

    @Test
    void reportsNestedArrayIndexAndRejectsUnknownEnumNames() {
        var output = StructuredOutput.of(Directory.class);
        String entry = """
                {"members":[{"name":"a","age":1},{"name":"b","age":2}],
                 "kind":"HOME","active":true,"codes":[1,2]}
                """;
        invalid(output, entry.replace("\"age\":2", "\"age\":null"), "$.members[1].age");
        invalid(output, entry.replace("HOME", "home"), "$.kind");
        invalid(output, entry.replace("true", "\"true\""), "$.active");
        invalid(output, entry.replace("[1,2]", "[1,\"private-code\"]"), "$.codes[1]");
        invalid(output, entry.replace("[1,2]", "null"), "$.codes");
        invalid(output, entry.replace("\"age\":2", "\"age\":2,\"private-unknown\":1"), "$.members[1]");
    }

    @Test
    void numericRangeChecksAreExactForIntegralsAndFiniteForFloatingPoints() {
        record Numbers(byte a, Short b, Long c, BigInteger d, BigDecimal e, float f, Double g) {}
        var output = StructuredOutput.of(Numbers.class);
        String json = """
                {"a":-128,"b":32767,"c":9223372036854775807,"d":9223372036854775808123,
                 "e":1.2345678901234567890123456789,"f":2.5,"g":3}
                """;
        var result = output.parse(json);
        assertEquals(new Numbers(Byte.MIN_VALUE, Short.MAX_VALUE, Long.MAX_VALUE,
                new BigInteger("9223372036854775808123"), new BigDecimal("1.2345678901234567890123456789"),
                2.5f, 3.0), result);
        invalid(output, json.replace("-128", "-129"), "$.a");
        invalid(output, json.replace("32767", "32768"), "$.b");
        invalid(output, json.replace("5807,", "5808,"), "$.c");
        invalid(output, json.replace("2.5", "1e500"), "$.f");
        invalid(output, json.replace("2.5", "1e-500"), "$.f");
        invalid(output, json.replace("\"g\":3", "\"g\":1e800"), "$.g");
        invalid(output, json.replace("\"g\":3", "\"g\":1e-800"), "$.g");
    }

    @Test
    void constructorRejectionDoesNotDiscloseHostDiagnosticsOrValues() {
        record PrivateValue(String value) {
            PrivateValue {
                throw new IllegalArgumentException("private-diagnostic " + value);
            }
        }
        record Envelope(PrivateValue nested) {}
        invalid(StructuredOutput.of(Envelope.class), "{\"nested\":{\"value\":\"private-data\"}}", "$.nested");
    }

    @Test
    void concurrentParsesShareOnlyTheTypeDescription() throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var results = new ArrayList<Future<Person>>();
            for (int i = 0; i < 100; i++) {
                int age = i;
                results.add(executor.submit(() -> PERSON.parse(VALID.replace("28", String.valueOf(age)))));
            }
            for (int i = 0; i < results.size(); i++) {
                assertEquals(new Person("张三", i), results.get(i).get(5, TimeUnit.SECONDS));
            }
        }
    }

    private static void invalid(StructuredOutput<?> output, String json, String path) {
        var error = assertThrows(OutputValidationException.class, () -> output.parse(json));
        assertEquals(path, error.path());
        assertSafe(error);
    }

    private static void assertSafe(RuntimeException error) {
        assertNull(error.getCause());
        assertEquals(0, error.getSuppressed().length);
        assertFalse(error.toString().contains("private-"));
    }
}
