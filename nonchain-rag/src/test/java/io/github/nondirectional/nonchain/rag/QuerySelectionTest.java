package io.github.nondirectional.nonchain.rag;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class QuerySelectionTest {
    @Test
    void selectsModeByAvailableInput() {
        assertEquals(RetrievalMode.BM25, SearchQuery.builder().text("Elasticsearch").build().mode());
        assertEquals(RetrievalMode.KNN, SearchQuery.builder().vector(0.1f, 0.2f).build().mode());
        assertEquals(RetrievalMode.HYBRID, SearchQuery.builder().text("检索词").vector(1, 2).build().mode());
    }

    @Test
    void requiresAUsableQuery() {
        assertThrows(IllegalArgumentException.class, () -> SearchQuery.builder().build());
        assertThrows(IllegalArgumentException.class, () -> SearchQuery.builder().text("   ").build());
        assertThrows(IllegalArgumentException.class, () -> SearchQuery.builder().vector(new float[0]).build());
        for (var vector : List.of(new float[] { 0, 0 }, new float[] { Float.NaN }, new float[] { Float.NEGATIVE_INFINITY })) {
            assertThrows(IllegalArgumentException.class, () -> SearchQuery.builder().text("text").vector(vector).build());
        }
    }

    @Test
    void tracksSuppliedInputs() {
        var text = SearchQuery.builder().text("test").build();
        assertTrue(text.hasText());
        assertFalse(text.hasVector());
        assertNull(text.vector());
        var vector = SearchQuery.builder().vector(0.1f).build();
        assertFalse(vector.hasText());
        assertTrue(vector.hasVector());
        assertNull(vector.text());
        var both = SearchQuery.builder().text("test").vector(0.1f).build();
        assertTrue(both.hasText());
        assertTrue(both.hasVector());
    }

    @Test
    void trimsTextWithoutRewritingKeys() {
        var query = SearchQuery.builder().text("  test  ").documentIds(List.of("  d ")).build();
        assertEquals("test", query.text());
        assertEquals(List.of("  d "), query.documentIds());
    }

    @Test
    void preservesMetadataFilter() {
        var filter = MetadataFilter.condition("tag", MetadataFilter.Operator.EQ, "java");
        var builder = SearchQuery.builder().text("test");
        assertNull(builder.build().metadataFilter());
        var query = builder.metadataFilter(filter).build();
        builder.metadataFilter(null);
        assertSame(filter, query.metadataFilter());
        assertEquals(MetadataFilter.Type.CONDITION, query.metadataFilter().type());
        assertEquals("tag", query.metadataFilter().key());
        assertNull(builder.build().metadataFilter());
        assertFalse(query.toString().contains("java"));
    }

    @Test
    void canSetOrClearVectorOnOneBuilder() {
        var builder = SearchQuery.builder().vector(0.5f, 0.6f);
        var vector = builder.build();
        assertEquals(RetrievalMode.KNN, vector.mode());
        assertArrayEquals(new float[] { 0.5f, 0.6f }, vector.vector());
        var text = builder.vector((float[]) null).text("test").build();
        assertEquals(RetrievalMode.BM25, text.mode());
        assertTrue(vector.hasVector());
    }
}
