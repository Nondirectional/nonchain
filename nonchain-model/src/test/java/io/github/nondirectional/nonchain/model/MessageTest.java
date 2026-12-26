package io.github.nondirectional.nonchain.model;

import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.function.BiConsumer;

import static org.junit.jupiter.api.Assertions.*;

class MessageTest {
    private static final ToolCall CALL = new ToolCall("id1", "weather", "{}");

    @Test
    void exposesOnlyModelRolesWithPairedCallsAndResults() {
        var system = Message.system("system");
        var user = Message.user("user");
        var assistant = Message.assistant("answer");
        var calling = Message.assistant("", List.of(CALL));
        var result = Message.toolResult(CALL.id(), "rain");
        assertEquals(Message.Role.SYSTEM, system.role());
        assertEquals(Message.Role.USER, user.role());
        assertEquals(Message.Role.ASSISTANT, assistant.role());
        assertEquals(Message.Role.ASSISTANT, calling.role());
        assertEquals(Message.Role.TOOL, result.role());
        assertEquals(calling.toolCalls().getFirst().id(), result.toolCallId());
        assertEquals("rain", result.text());
        assertTrue(calling.parts().isEmpty());
    }

    @Test
    void ownsOrderedPartsAndImageBytes() {
        byte[] source = {1, 2};
        var image = ImagePart.of("image/png", source);
        var remote = new ImageUrlPart(URI.create("https://example.org/image.png?key=secret"));
        ContentPart[] parts = {new TextPart("A"), image, remote, new TextPart("B")};
        var message = Message.user(parts);
        parts[0] = new TextPart("changed");
        source[0] = 3;
        image.bytes()[1] = 4;

        assertEquals("AB", message.text());
        assertEquals(ImagePart.of("IMAGE/PNG", new byte[]{1, 2}), message.parts().get(1));
        assertArrayEquals(new byte[]{1, 2}, image.bytes());
        assertFalse(remote.toString().contains("secret"));
        assertThrows(UnsupportedOperationException.class, () -> message.parts().clear());
    }

    @Test
    void rejectsInvalidImagesRolesAndAmbiguousCallIds() {
        assertThrows(IllegalArgumentException.class, () -> ImagePart.of("text/plain", new byte[]{1}));
        assertThrows(IllegalArgumentException.class, () -> ImagePart.of("image/png", new byte[0]));
        assertThrows(IllegalArgumentException.class, () -> new ImageUrlPart(URI.create("file:///tmp/private")));
        assertThrows(IllegalArgumentException.class, () -> Message.user());
        assertThrows(IllegalArgumentException.class, () -> Message.toolResult(" ", "answer"));
        assertThrows(IllegalArgumentException.class, () -> Message.assistant("", List.of(CALL, CALL)));
        assertThrows(IllegalArgumentException.class, () -> new Message(Message.Role.USER,
                List.of(new TextPart("hi")), List.of(CALL), null));
        assertThrows(IllegalArgumentException.class, () -> new Message(Message.Role.SYSTEM,
                List.of(ImagePart.of("image/png", new byte[]{1})), List.of(), null));
    }

    @Test
    void assistantCallsAreSnapshots() {
        var calls = new ArrayList<>(List.of(CALL));
        var message = Message.assistant("working", calls);
        calls.clear();
        assertEquals(List.of(CALL), message.toolCalls());
        assertThrows(UnsupportedOperationException.class, () -> message.toolCalls().clear());
    }

    @Test
    void toolSchemaFreezesAllNestedContainers() {
        var required = new ArrayList<>(List.of("city"));
        var property = new HashMap<String, Object>();
        property.put("type", "string");
        var source = new HashMap<String, Object>();
        source.put("required", required);
        source.put("properties", Map.of("city", property));
        var tool = new ToolSchema("weather", "lookup", new JsonSchema(source));
        required.clear();
        property.clear();
        source.clear();

        var snapshot = tool.parameters().definition();
        assertEquals(Map.of("required", List.of("city"), "properties",
                Map.of("city", Map.of("type", "string"))), snapshot);
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        assertThrows(UnsupportedOperationException.class, () -> ((List<?>) snapshot.get("required")).clear());
        assertThrows(UnsupportedOperationException.class,
                () -> ((Map<?, ?>) ((Map<?, ?>) snapshot.get("properties")).get("city")).clear());
    }

    @Test
    void evenACallerRetainingTraversalCallbacksCannotModifyABuiltRequest() {
        class RetainingMap extends AbstractMap<String, Object> {
            private BiConsumer<? super String, ? super Object> retained;

            @Override
            public Set<Entry<String, Object>> entrySet() {
                return Map.<String, Object>of("type", "string").entrySet();
            }

            @Override
            public void forEach(BiConsumer<? super String, ? super Object> action) {
                retained = action;
                super.forEach(action);
            }
        }
        var nested = new RetainingMap();
        var schema = new JsonSchema(Map.of("city", nested));
        var request = ModelRequest.user("lookup").toBuilder()
                .tools(List.of(new ToolSchema("weather", "query", schema))).build();
        int originalHash = request.hashCode();
        if (nested.retained != null) {
            nested.retained.accept("type", "number");
        }
        assertEquals(Map.of("city", Map.of("type", "string")),
                request.tools().getFirst().parameters().definition());
        assertEquals(originalHash, request.hashCode());
    }

    @Test
    void rejectsNonJsonSchemaDataAndCycles() {
        for (Object value : List.of(Double.NaN, new StringBuilder("mutable"), Map.of(42, true))) {
            assertThrows(IllegalArgumentException.class, () -> new JsonSchema(Map.of("key", value)));
        }
        var cycle = new HashMap<String, Object>();
        cycle.put("self", cycle);
        assertThrows(IllegalArgumentException.class, () -> new JsonSchema(cycle));
    }
}
