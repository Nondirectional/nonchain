package io.github.nondirectional.nonchain.elasticsearch;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Random;

import static org.junit.jupiter.api.Assertions.*;

class NumericKeyTest {
    @Test
    void orderingMatchesDecimalComparisonsIncludingAdjacentLargeIntegersAndSubnormals() {
        var numbers = new ArrayList<Number>(List.of(Long.MIN_VALUE, -Double.MAX_VALUE, -Double.MIN_VALUE,
                -42L, -42.0, -1, -0.0, 0L, 0.0, Double.MIN_VALUE, Double.MIN_NORMAL, 1, 1L, 1.0, 1.25,
                9007199254740992L, 9007199254740993L, Long.MAX_VALUE, Double.MAX_VALUE));
        var random = new Random(72104);
        for (int i = 0; i < 10_000; i++) {
            numbers.add(random.nextLong());
            var value = Double.longBitsToDouble(random.nextLong());
            if (Double.isFinite(value)) {
                numbers.add(value);
            }
        }
        numbers.sort(Comparator.comparing(n -> new BigDecimal(n.toString())));
        for (int i = 1; i < numbers.size(); i++) {
            var previous = numbers.get(i - 1);
            var next = numbers.get(i);
            int order = new BigDecimal(previous.toString()).compareTo(new BigDecimal(next.toString()));
            assertEquals(order, Integer.signum(EsFields.numericKey(previous).compareTo(EsFields.numericKey(next))));
        }
    }
}
