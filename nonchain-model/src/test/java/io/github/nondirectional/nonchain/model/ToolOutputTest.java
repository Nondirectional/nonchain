package io.github.nondirectional.nonchain.model;

import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.math.BigInteger;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

import static org.junit.jupiter.api.Assertions.*;

class ToolOutputTest {
    private enum Status {
        OK;

        @Override
        public String toString() {
            return "private-data";
        }
    }

    @Test
    void stringsStayPlainAndOtherScalarsProduceJson() {
        assertEquals("a\nb", ToolOutput.of(String.class).format("a\nb"));
        assertEquals("\"OK\"", ToolOutput.of(Status.class).format(Status.OK));
        assertEquals("true", ToolOutput.of(boolean.class).format(true));
        assertEquals("17", ToolOutput.of(Integer.class).format(17));
        assertEquals("-0.0", ToolOutput.of(Double.class).format(-0.0));
        assertEquals("12345678901234567890",
                ToolOutput.of(BigInteger.class).format(new BigInteger("12345678901234567890")));
        assertEquals("0.100", ToolOutput.of(BigDecimal.class).format(new BigDecimal("0.100")));
        assertThrows(IllegalArgumentException.class, () -> ToolOutput.of(Object.class));
        assertThrows(IllegalArgumentException.class, () -> ToolOutput.of(String[].class));
        assertThrows(OutputValidationException.class, () -> ToolOutput.of(Double.class).format(Double.NaN));
        assertThrows(OutputValidationException.class, () -> ToolOutput.of(Float.class).format(Float.POSITIVE_INFINITY));
        assertThrows(OutputValidationException.class, () -> ToolOutput.of(String.class).format(null));
    }

    @Test
    void recordsRetainFieldOrderAndProduceRoundTrippableBusinessData() {
        record Nested(String city, double temperature) {}
        record Report(Nested weather, int[] values, Set<Status> statuses, Map<String, List<Short>> counts,
                      Optional<Integer> code, Map<String, Object> json) {}
        var report = new Report(new Nested("杭\"州", 22.0), new int[]{2, 1}, Set.of(Status.OK),
                Map.of("a", List.of((short) 10)), Optional.empty(),
                Map.of("items", Arrays.asList(BigDecimal.TEN, true, null)));
        var json = ToolOutput.of(Report.class).format(report);
        assertEquals("""
                {"weather":{"city":"杭\\"州","temperature":22.0},"values":[2,1],"statuses":["OK"],\
                "counts":{"a":[10]},"code":null,"json":{"items":[10,true,null]}}""", json);
        var decoded = ToolParameters.of(Report.class).parse(json);
        assertEquals(report.weather(), decoded.weather());
        assertArrayEquals(report.values(), decoded.values());
        assertEquals(report.statuses(), decoded.statuses());
        assertEquals(report.counts(), decoded.counts());
        assertEquals(report.code(), decoded.code());
        assertEquals(Map.of("items", Arrays.asList(BigInteger.TEN, true, null)), decoded.json());
    }

    @Test
    void readAndWriteCountEvenAnEmptyInnermostContainer() {
        record Envelope(Map<String, Object> payload) {}
        var output = ToolOutput.of(Envelope.class);
        var input = ToolParameters.of(Envelope.class);
        for (Object leaf : List.of(List.of(), Map.of(), List.of(true))) {
            // The envelope and payload take two levels, the leaf takes one.
            Object nested = leaf;
            for (int i = 0; i < 125; i++) {
                nested = List.of(nested);
            }
            var limit = new Envelope(Map.of("items", nested));
            assertEquals(limit, input.parse(output.format(limit)));
            var beyond = new Envelope(Map.of("items", List.of(nested)));
            var failure = assertThrows(OutputValidationException.class, () -> output.format(beyond));
            assertNull(failure.getCause());
        }
    }

    @Test
    void noImplicitSerializationOfArbitraryDynamicObjectsOrExceptions() {
        record Dynamic(Map<String, Object> data) {}
        record Secret(String value) {}
        var cycle = new ArrayList<>();
        cycle.add(cycle);
        for (Object value : List.of(new Secret("private-data"), new Object(), cycle, Double.NEGATIVE_INFINITY)) {
            var failure = assertThrows(OutputValidationException.class,
                    () -> ToolOutput.of(Dynamic.class).format(new Dynamic(Map.of("private-data", value))));
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains("private-data"));
        }
        record Bad(String text) {
            public String text() {
                throw new IllegalStateException(text);
            }
        }
        var failure = assertThrows(OutputValidationException.class,
                () -> ToolOutput.of(Bad.class).format(new Bad("private-data")));
        assertNull(failure.getCause());
        assertFalse(failure.toString().contains("private-data"));
    }
}
