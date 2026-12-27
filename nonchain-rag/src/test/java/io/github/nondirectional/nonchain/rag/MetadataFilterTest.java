package io.github.nondirectional.nonchain.rag;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static io.github.nondirectional.nonchain.rag.MetadataFilter.*;
import static io.github.nondirectional.nonchain.rag.MetadataFilter.Operator.*;
import static org.junit.jupiter.api.Assertions.*;

class MetadataFilterTest {
    private final MetadataFilter tag = condition("tag", EQ, "java");
    private final MetadataFilter year = condition("year", GT, 2020);
    private final Map<String, Object> data = Map.of("tag", "java", "year", 2024L, "visible", true);

    @Test
    void equalityMatchesExactFields() {
        assertEquals(Type.CONDITION, tag.type());
        assertEquals("tag", tag.key());
        assertEquals(EQ, tag.operator());
        assertEquals("java", tag.value());
        assertTrue(tag.children().isEmpty());
        assertTrue(tag.test(data));
        assertFalse(tag.test(Map.of("tag", "Java")));
        assertFalse(tag.test(Map.of()));
        assertTrue(condition("a.b", EQ, "c").test(Map.of("a.b", "c")));
        assertTrue(condition("year", EQ, 2024).test(data));
        assertFalse(condition("year", EQ, "2024").test(data));
    }

    @Test
    void nonEqualityIncludesMissing() {
        var filter = condition("status", NE, "draft");
        assertEquals(NE, filter.operator());
        assertTrue(filter.test(data));
        assertTrue(filter.test(Map.of("status", "published")));
        assertFalse(filter.test(Map.of("status", "draft")));
    }

    @Test
    void numericAndStringRanges() {
        assertTrue(year.test(data));
        assertFalse(condition("year", GT, 2024).test(data));
        assertTrue(condition("year", GTE, 2024.0).test(data));
        assertTrue(condition("year", LT, 2024.5).test(data));
        assertTrue(condition("year", LTE, 2024).test(data));
        assertFalse(condition("year", LTE, 2023).test(data));
        assertFalse(condition("missing", GT, 0).test(data));
        assertFalse(condition("tag", LT, 1).test(data));
        assertTrue(condition("tag", LT, "python").test(data));
        assertTrue(condition("tag", GT, "\uE000").test(Map.of("tag", "😄")));
        assertTrue(condition("id", GT, 9007199254740992L).test(Map.of("id", 9007199254740993L)));
        assertFalse(condition("id", EQ, 9007199254740992.0).test(Map.of("id", 9007199254740993L)));
    }

    @Test
    void inCopiesAllCandidates() {
        var values = new ArrayList<>(List.of("java", "python"));
        var filter = condition("tag", IN, values);
        values.clear();
        assertEquals(IN, filter.operator());
        assertTrue(filter.test(data));
        assertFalse(filter.test(Map.of("tag", "rust")));
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) filter.value()).clear());
        assertTrue(condition("visible", IN, List.of(1L, "yes", true)).test(data));
        assertFalse(condition("visible", IN, List.of("true")).test(data));
    }

    @Test
    void existenceRequiresOnlyAField() {
        var filter = condition("visible", EXISTS, null);
        assertEquals(EXISTS, filter.operator());
        assertNull(filter.value());
        assertTrue(filter.test(Map.of("visible", false)));
        assertTrue(filter.test(Map.of("visible", "")));
        assertFalse(filter.test(Map.of()));
    }

    @Test
    void invalidConditionsFailFast() {
        assertThrows(IllegalArgumentException.class, () -> condition(null, EQ, 1));
        assertThrows(IllegalArgumentException.class, () -> condition(" ", EQ, 1));
        assertThrows(IllegalArgumentException.class, () -> condition("field", null, 1));
        for (Operator op : Operator.values()) {
            if (op != EXISTS) {
                assertThrows(IllegalArgumentException.class, () -> condition("field", op, null));
            }
        }
        for (Object value : List.of(new StringBuilder("x"), Double.NaN, Double.POSITIVE_INFINITY, data)) {
            assertThrows(IllegalArgumentException.class, () -> condition("field", EQ, value));
        }
        assertThrows(IllegalArgumentException.class, () -> condition("field", IN, "abc"));
        assertThrows(IllegalArgumentException.class, () -> condition("field", IN, List.of()));
        assertThrows(IllegalArgumentException.class, () -> condition("field", IN, Arrays.asList(1, null)));
        assertThrows(IllegalArgumentException.class, () -> condition("field", GT, true));
        assertThrows(IllegalArgumentException.class, () -> condition("field", EXISTS, true));
    }

    @Test
    void andRequiresAllChildren() {
        var filter = and(List.of(tag, year));
        assertEquals(Type.AND, filter.type());
        assertNull(filter.key());
        assertNull(filter.operator());
        assertNull(filter.value());
        assertEquals(2, filter.children().size());
        assertSame(tag, filter.children().get(0));
        assertSame(year, filter.children().get(1));
        assertTrue(filter.test(data));
        assertFalse(filter.test(Map.of("tag", "java")));
    }

    @Test
    void invalidConjunctions() {
        assertThrows(IllegalArgumentException.class, () -> and(null));
        assertThrows(IllegalArgumentException.class, () -> and(List.of()));
        assertThrows(NullPointerException.class, () -> and(Arrays.asList(tag, null)));
    }

    @Test
    void orRequiresAnyChild() {
        var filter = or(List.of(tag, year));
        assertEquals(Type.OR, filter.type());
        assertEquals(2, filter.children().size());
        assertTrue(filter.test(Map.of("year", 2030)));
        assertFalse(filter.test(Map.of("tag", "other")));
    }

    @Test
    void invalidDisjunctions() {
        assertThrows(IllegalArgumentException.class, () -> or(null));
        assertThrows(IllegalArgumentException.class, () -> or(List.of()));
        assertThrows(NullPointerException.class, () -> or(Arrays.asList(null, tag)));
    }

    @Test
    void negationUsesOneChild() {
        assertThrows(IllegalArgumentException.class, () -> not(null));
        var filter = not(tag);
        assertEquals(Type.NOT, filter.type());
        assertNull(filter.key());
        assertNull(filter.operator());
        assertNull(filter.value());
        assertEquals(1, filter.children().size());
        assertSame(tag, filter.children().getFirst());
        assertTrue(filter.test(Map.of()));
        assertFalse(filter.test(data));
    }

    @Test
    void immutableChildren() {
        var mutable = new ArrayList<>(List.of(tag, year));
        var filter = and(mutable);
        mutable.clear();
        assertEquals(2, filter.children().size());
        for (var item : List.of(tag, filter, or(List.of(tag)), not(tag))) {
            assertThrows(UnsupportedOperationException.class, () -> item.children().add(tag));
        }
    }

    @Test
    void nestedExpressions() {
        var draft = not(condition("status", NE, "draft"));
        var filter = or(List.of(and(List.of(tag, year)), draft));
        assertEquals(Type.OR, filter.type());
        assertEquals(2, filter.children().size());
        assertEquals(Type.AND, filter.children().getFirst().type());
        assertEquals(Type.NOT, filter.children().getLast().type());
        assertTrue(filter.test(data));
        assertTrue(filter.test(Map.of("status", "draft")));
        assertFalse(filter.test(Map.of("status", "published", "tag", "java")));
        assertFalse(filter.toString().contains("draft"));
    }

    @Test
    void operationAndNodeTypes() {
        assertTrue(List.of(Operator.values()).containsAll(List.of(EQ, NE, GT, GTE, LT, LTE, IN, EXISTS)));
        assertTrue(List.of(Type.values()).containsAll(List.of(Type.CONDITION, Type.AND, Type.OR, Type.NOT)));
    }

    @Test
    void limitsDepthAndExpandedSizeBeforeTraversal() {
        assertThrows(IllegalArgumentException.class, () -> {
            var next = tag;
            for (int i = 0; i < 64; i++) {
                next = not(next);
            }
        });
        assertThrows(IllegalArgumentException.class, () -> {
            var next = tag;
            for (int i = 0; i < 24; i++) {
                next = or(List.of(next, next));
            }
        });
    }
}
