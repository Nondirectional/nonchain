package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.TokenUsage;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class TraceCodecTest {
    private static TraceSpan root(TraceSpan.Outcome outcome) {
        return new TraceSpan(1, 0, TraceSpan.Kind.RUN, 0, 0, outcome, 100, 25, Map.of("maxSteps", 10));
    }

    private static RunTrace trace() {
        var messages = List.of(Map.of("role", "USER", "content", "可导出"));
        var model = new TraceSpan(2, 1, TraceSpan.Kind.MODEL, 1, 0, TraceSpan.Outcome.OK,
                101, 15, Map.of("messages", messages, "tokens", 12));
        var tool = new TraceSpan(3, 2, TraceSpan.Kind.TOOL, 1, 1, TraceSpan.Outcome.DENIED,
                102, 2, Map.of("allowed", false));
        return new RunTrace(RunId.create(), RunStatus.STEP_LIMIT_REACHED, 1, OptionalLong.of(8192),
                Optional.of(new TokenUsage(10, 2)), Optional.empty(),
                List.of(root(TraceSpan.Outcome.STOPPED), model, tool));
    }

    @Test
    void versionedFormatPreservesTreeMetadataAndNativeTypes() {
        var trace = trace();
        var encoded = TraceCodec.encode(trace);
        assertTrue(encoded.startsWith("{\"version\":1,"));
        assertTrue(encoded.contains("\"messages\":[{\"content\":\"可导出\",\"role\":\"USER\"}]"));
        assertTrue(encoded.contains("\"tokens\":12"));
        assertTrue(encoded.contains("\"allowed\":false"));
        assertFalse(encoded.contains("sessionId"));
        var restored = TraceCodec.decode(encoded);
        assertEquals(trace, restored);
        assertEquals(encoded, TraceCodec.encode(restored));
        assertFalse(restored.toString().contains("可导出"));
        assertFalse(restored.spans().toString().contains("可导出"));
    }

    @Test
    void errorAndUnknownUsageStayDistinctFromAZeroTokenSuccess() {
        var failed = new RunTrace(RunId.create(), RunStatus.FAILED, 0, OptionalLong.empty(), Optional.empty(),
                Optional.of(RunFailure.MODEL_ERROR), List.of(root(TraceSpan.Outcome.ERROR)));
        assertEquals(failed, TraceCodec.decode(TraceCodec.encode(failed)));
        assertTrue(TraceCodec.encode(failed).contains("\"usage\":null"));
        var emptyUsage = new RunTrace(RunId.create(), RunStatus.CANCELLED, 0, OptionalLong.empty(),
                Optional.of(new TokenUsage(0, 0)), Optional.empty(), List.of(root(TraceSpan.Outcome.CANCELLED)));
        assertEquals(emptyUsage, TraceCodec.decode(TraceCodec.encode(emptyUsage)));
    }

    @Test
    void attributeSnapshotsPreserveNullsAndNestedValuesWithoutRetainingContainers() {
        var values = new ArrayList<>(Arrays.asList("hello", null, true, 7, 2.5));
        var source = new HashMap<String, Object>();
        source.put("values", values);
        source.put("missing", null);
        var span = new TraceSpan(1, 0, TraceSpan.Kind.RUN, 0, 0, TraceSpan.Outcome.OK, 0, 0, source);
        source.clear();
        values.clear();
        var restored = TraceCodec.decodeAttributes(TraceCodec.encodeAttributes(span.attributes()));
        assertEquals(span.attributes(), restored);
        assertTrue(restored.containsKey("missing"));
        assertEquals(Arrays.asList("hello", null, true, 7L, 2.5), restored.get("values"));
        assertThrows(UnsupportedOperationException.class, restored::clear);
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) restored.get("values")).clear());
        for (var empty : Arrays.asList(null, "", "  ", "{}")) {
            assertTrue(TraceCodec.decodeAttributes(empty).isEmpty());
        }
    }

    @Test
    void rejectsMalformedEnvelopeUnsupportedVersionAndBadParentsWithoutEchoingInputs() {
        var encoded = TraceCodec.encode(trace());
        for (var invalid : List.of(encoded + " []", encoded.replace("\"version\":1", "\"version\":2"),
                encoded.replace("\"version\":1", "\"version\":1,\"version\":1"),
                encoded.replace("\"parent\":2", "\"parent\":1"),
                encoded.replace("\"contextWindow\":8192", "\"contextWindow\":1.5"),
                encoded.replace("\"completedSteps\":1", "\"completedSteps\":2147483648"),
                encoded.replace("STEP_LIMIT_REACHED", "sensitive"), "{\"sensitive\":true}", "[]", "")) {
            var error = assertThrows(IllegalArgumentException.class, () -> TraceCodec.decode(invalid));
            assertNull(error.getCause());
            assertEquals("Invalid trace data", error.getMessage());
        }
        var cycle = new HashMap<String, Object>();
        cycle.put("cycle", cycle);
        assertThrows(IllegalArgumentException.class, () -> TraceCodec.encodeAttributes(cycle));
        assertThrows(IllegalArgumentException.class, () -> TraceCodec.encodeAttributes(Map.of("nan", Double.NaN)));
        assertThrows(IllegalArgumentException.class, () -> TraceCodec.decodeAttributes("{\"key\":1,\"key\":2}"));
        assertThrows(IllegalArgumentException.class, () -> TraceCodec.decodeAttributes("[]"));
    }

    @Test
    void exportedKeysAndValuesRespectTheSameLimitsAsTheReader() {
        var key = "界\"".repeat(25_000);
        var valid = Map.of(key, List.of("可读", "🧩"));
        assertEquals(valid, TraceCodec.decodeAttributes(TraceCodec.encodeAttributes(valid)));
        var invalidKey = key + "x";
        assertThrows(IllegalArgumentException.class,
                () -> TraceCodec.encodeAttributes(Map.of("nested", Map.of(invalidKey, 3))));
        var error = assertThrows(IllegalArgumentException.class,
                () -> TraceCodec.encodeAttributes(Map.of("item", "sensitive" + "x".repeat(20_000_000))));
        assertFalse(error.getMessage().contains("sensitive"));
        assertNull(error.getCause());
    }
}
