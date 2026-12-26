package io.github.nondirectional.nonchain.model;

import io.github.nondirectional.nonchain.core.CancellationToken;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class EmbeddingModelTest {
    @Test
    void singleAndBatchCallsUseTheSameProviderWithoutDimensionProbes() {
        var calls = new AtomicInteger();
        EmbeddingModel model = (texts, cancellation) -> {
            cancellation.throwIfCancelled();
            calls.incrementAndGet();
            return texts.stream().map(s -> Embedding.of(s.length(), s.charAt(0))).toList();
        };

        var vector = model.embed("abc");
        assertEquals(2, vector.dimensions());
        assertEquals(1, calls.get());
        assertEquals(List.of(Embedding.of(1, 'z'), vector), model.embedAll(List.of("z", "abc")));
        assertEquals(2, calls.get());
        assertThrows(CancellationException.class, () -> model.embedAll(List.of("x"), () -> true));
        assertEquals(2, calls.get());
    }

    @Test
    void rejectsBlankInputAndInvalidSingleResults() {
        EmbeddingModel empty = (texts, cancellation) -> {
            assertSame(CancellationToken.NONE, cancellation);
            assertEquals(List.of("abc"), texts);
            return List.of();
        };
        assertThrows(IllegalArgumentException.class, () -> empty.embed(" "));
        assertThrows(IllegalArgumentException.class, () -> empty.embed(null));
        assertThrows(IllegalStateException.class, () -> empty.embed("abc"));
    }

    @Test
    void vectorsHaveValueSemanticsAndOwnTheirStorage() {
        float[] source = {1, 2, 3};
        var vector = Embedding.of(source);
        source[0] = 8;
        vector.toArray()[1] = 9;

        assertEquals(1, vector.value(0));
        assertArrayEquals(new float[]{1, 2, 3}, vector.toArray());
        var copy = Embedding.of(1, 2, 3);
        assertEquals(copy, vector);
        assertEquals(copy.hashCode(), vector.hashCode());
        assertNotEquals(Embedding.of(1, 2, 4), vector);
    }

    @Test
    void rejectsEmptyAndNonFiniteVectors() {
        assertThrows(IllegalArgumentException.class, Embedding::of);
        for (float invalid : new float[]{Float.NaN, Float.POSITIVE_INFINITY, Float.NEGATIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> Embedding.of(1, invalid));
        }
    }
}
