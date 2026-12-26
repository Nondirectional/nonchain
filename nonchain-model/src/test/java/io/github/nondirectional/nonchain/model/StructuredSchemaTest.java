package io.github.nondirectional.nonchain.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class StructuredSchemaTest {
    private enum Mode {
        SHORT, LONG;

        @Override
        public String toString() {
            return "label";
        }
    }

    private record Choice(Mode mode, boolean selected, BigDecimal price) {}
    private record Tree(List<Tree> children) {}

    @Test
    void derivesOrderedClosedObjectsForNestedRecordsArraysListsAndEnums() {
        record Order(String customer, int age, List<Choice> options, Choice fallback, long[] sizes) {}
        var output = StructuredOutput.of(Order.class);
        var schema = output.schema();
        assertSame(schema, output.schema());
        var root = schema.definition();
        assertEquals("object", root.get("type"));
        assertEquals(false, root.get("additionalProperties"));
        var names = List.of("customer", "age", "options", "fallback", "sizes");
        assertEquals(names, root.get("required"));
        var fields = (Map<?, ?>) root.get("properties");
        assertEquals(names, List.copyOf(fields.keySet()));
        assertEquals(Map.of("type", "integer"), fields.get("age"));
        assertEquals(Map.of("type", "string"), fields.get("customer"));
        assertEquals(Map.of("type", "array", "items", Map.of("type", "integer")), fields.get("sizes"));
        var choice = Map.of("type", "object", "additionalProperties", false,
                "required", List.of("mode", "selected", "price"), "properties", Map.of(
                "mode", Map.of("type", "string", "enum", List.of("SHORT", "LONG")),
                "selected", Map.of("type", "boolean"), "price", Map.of("type", "number")));
        assertEquals(choice, fields.get("fallback"));
        assertEquals(Map.of("type", "array", "items", choice), fields.get("options"));
        assertThrows(UnsupportedOperationException.class, fields::clear);
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) root.get("required")).clear());
    }

    @Test
    void rejectsCyclesUnboundedAndAmbiguousTypes() {
        record Generic<T>(T item) {}
        record Opaque(Object item) {}
        record Wildcard(List<?> values) {}
        record WildcardArray(List<?>[] values) {}
        @SuppressWarnings("rawtypes")
        record RawArray(List[] values) {}
        record Dynamic(Map<String, String> items) {}
        record Nested(Choice[] items, List<List<Integer>> values) {}
        assertDoesNotThrow(() -> StructuredOutput.of(Nested.class));
        for (var type : List.of(String.class, Integer.class, List.class, Tree.class, Generic.class,
                Opaque.class, Wildcard.class, WildcardArray.class, RawArray.class, Dynamic.class)) {
            assertThrows(IllegalArgumentException.class, () -> StructuredOutput.of(type));
        }
    }
}
