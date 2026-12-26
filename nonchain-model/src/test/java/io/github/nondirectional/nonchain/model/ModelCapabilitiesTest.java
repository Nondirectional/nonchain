package io.github.nondirectional.nonchain.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.EnumSet;
import java.util.List;
import java.util.Map;
import java.util.OptionalInt;
import java.util.OptionalLong;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class ModelCapabilitiesTest {
    private static final ModelCapabilities LIMITS = ModelCapabilities.of(8192, 1024, TOOLS);

    @Test
    void freezesDeclaredFeaturesIncludingMultipleSystemMessages() {
        var features = EnumSet.of(MULTIPLE_SYSTEM_MESSAGES);
        var capabilities = new ModelCapabilities(OptionalLong.empty(), OptionalInt.empty(), features);
        features.clear();
        assertTrue(capabilities.supports(MULTIPLE_SYSTEM_MESSAGES));
        assertFalse(capabilities.supports(STREAMING));
        assertThrows(UnsupportedOperationException.class, () -> capabilities.features().clear());
        assertTrue(capabilities.contextWindow().isEmpty());
        assertTrue(capabilities.maxOutputTokens().isEmpty());
    }

    @Test
    void mergesOnlyMissingOptionsAndCopiesTheBuildersInputs() {
        var config = new ModelConfig("local", LIMITS, 0.8, 64, 0.9);
        var messages = new ArrayList<>(List.of(Message.user("secret")));
        var tools = new ArrayList<>(List.of(new ToolSchema("find", "secret", new JsonSchema(Map.of()))));
        var builder = ModelRequest.builder().messages(messages).tools(tools).temperature(0.0);
        var request = builder.build();
        messages.clear();
        tools.clear();
        builder.temperature(0.6).maxOutputTokens(32);
        var resolved = request.resolve(config);

        assertEquals("secret", resolved.messages().getFirst().text());
        assertEquals("find", resolved.tools().getFirst().name());
        assertEquals(0.0, resolved.temperature());
        assertEquals(64, resolved.maxOutputTokens());
        assertEquals(0.9, resolved.topP());
        assertNull(request.maxOutputTokens());
        assertEquals(request, request.toBuilder().build());
        assertThrows(UnsupportedOperationException.class, () -> resolved.tools().clear());
        assertThrows(UnsupportedOperationException.class, () -> request.messages().clear());
        assertFalse(request.toString().contains("secret"));
    }

    @Test
    void rejectsInvalidLimitsAndSamplingParameters() {
        assertThrows(IllegalArgumentException.class, () -> ModelCapabilities.of(0, 1));
        assertThrows(IllegalArgumentException.class, () -> ModelCapabilities.of(8, 9));
        assertThrows(IllegalArgumentException.class, () -> new ModelConfig("local", LIMITS, 1.0, 1025, null));
        assertThrows(IllegalArgumentException.class, () -> ModelRequest.builder().build());
        var builder = ModelRequest.user("hi").toBuilder();
        for (var invalid : new double[]{-0.1, Double.NaN, Double.POSITIVE_INFINITY}) {
            assertThrows(IllegalArgumentException.class, () -> builder.temperature(invalid).build());
        }
        builder.temperature(0.2);
        assertThrows(IllegalArgumentException.class, () -> builder.topP(1.01).build());
        assertThrows(IllegalArgumentException.class, () -> builder.topP(1.0).maxOutputTokens(0).build());
        var tool = new ToolSchema("a", "", new JsonSchema(Map.of()));
        assertThrows(IllegalArgumentException.class,
                () -> builder.maxOutputTokens(1).tools(List.of(tool, tool)).build());
    }

    @Test
    void checksWindowEvenWhenSeparateMaximumIsUnknown() {
        var capabilities = new ModelCapabilities(OptionalLong.of(32), OptionalInt.empty(), EnumSet.noneOf(
                ModelCapabilities.Feature.class));
        var config = new ModelConfig("local", capabilities);
        var request = ModelRequest.user("hi").toBuilder().maxOutputTokens(32).build();
        assertEquals(32, request.resolve(config).maxOutputTokens());
        assertThrows(IllegalArgumentException.class,
                () -> request.toBuilder().maxOutputTokens(33).build().resolve(config));
    }
}
