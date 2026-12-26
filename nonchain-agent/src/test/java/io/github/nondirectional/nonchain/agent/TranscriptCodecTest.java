package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ImagePart;
import io.github.nondirectional.nonchain.model.ImageUrlPart;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.TextPart;
import io.github.nondirectional.nonchain.model.ToolCall;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class TranscriptCodecTest {
    @Test
    void standaloneMessagesPreserveLowercaseRolesContentAndCallIds() {
        assertEquals("{\"version\":1,\"role\":\"user\",\"content\":\"你好\"}",
                TranscriptCodec.encodeMessage(Message.user("你好")));
        assertTrue(TranscriptCodec.encodeMessage(Message.assistant("您好")).contains("\"role\":\"assistant\""));
        assertTrue(TranscriptCodec.encodeMessage(Message.system("指令")).contains("\"role\":\"system\""));
        String result = TranscriptCodec.encodeMessage(Message.toolResult("call-1", "晴天"));
        assertTrue(result.contains("\"role\":\"tool\""));
        assertTrue(result.contains("\"toolCallId\":\"call-1\""));
        for (var message : List.of(Message.user("你好"), Message.assistant(""), Message.system("指令"),
                Message.toolResult("call-1", "晴天"), Message.user(new TextPart(""), new TextPart("🎯")))) {
            assertEquals(message, TranscriptCodec.decodeMessage(TranscriptCodec.encodeMessage(message)));
        }
    }

    @Test
    void explicitVersionIsRequiredForUserAssistantAndToolEvenWhenTheLegacyShapeLooksValid() {
        var user = "{\"role\":\"user\",\"content\":\"你好\"}";
        var assistant = "{\"role\":\"assistant\",\"content\":\"查询中\","
                + "\"toolCalls\":[{\"id\":\"call-1\",\"name\":\"get_weather\","
                + "\"arguments\":\"{\\\"city\\\":\\\"北京\\\"}\"}]}";
        var tool = "{\"role\":\"tool\",\"content\":\"晴天\",\"toolCallId\":\"call-1\"}";
        for (var legacy : List.of(user, assistant, tool)) {
            rejectMessage(legacy);
        }
        var call = new ToolCall("call-1", "get_weather", "{\"city\":\"北京\"}");
        assertEquals(Message.user("你好"), TranscriptCodec.decodeMessage(versioned(user)));
        assertEquals(Message.assistant("查询中", List.of(call)), TranscriptCodec.decodeMessage(versioned(assistant)));
        assertEquals(Message.toolResult("call-1", "晴天"), TranscriptCodec.decodeMessage(versioned(tool)));
    }

    private static String versioned(String json) {
        return "{\"version\":1," + json.substring(1);
    }

    @Test
    void preservesEmptyAssistantPartsRawToolArgumentsAndRepeatedIdsInLaterGroups() {
        var calls = List.of(new ToolCall("call-1", "search", "{ \"q\": \"test\" }\n"),
                new ToolCall("call-2", "lookup", "{malformed-but-preserved"));
        var noText = Message.assistant("", calls);
        var emptyText = new Message(Message.Role.ASSISTANT, List.of(new TextPart("")), calls, null);
        var json = TranscriptCodec.encodeMessage(noText);
        assertTrue(json.contains("\"toolCalls\""));
        assertTrue(json.contains("\"name\":\"search\""));
        assertEquals(noText, TranscriptCodec.decodeMessage(json));
        assertEquals(emptyText, TranscriptCodec.decodeMessage(TranscriptCodec.encodeMessage(emptyText)));
        assertNotEquals(emptyText, noText);
        var one = Message.toolResult("call-1", "first");
        var two = Message.toolResult("call-2", "TOOL_INVALID_ARGUMENTS");
        var transcript = new Transcript(List.of(Message.user("start"), noText, one, two, emptyText, one, two,
                Message.assistant("done")));
        assertRoundTrip(transcript);
        assertRoundTrip(new Transcript(List.of()));
    }

    @Test
    void multimodalPartsKeepOrderExactUrlAndImageBytesWithoutFetchingRemoteContent() {
        var url = new ImageUrlPart(URI.create("https://does-not-exist.invalid/图片.png?a=%2f&b=1#tag"));
        var user = Message.user(new TextPart("描述图片"), url);
        var json = TranscriptCodec.encodeMessage(user);
        assertTrue(json.contains("\"contentParts\""));
        assertTrue(json.contains("\"type\":\"text\""));
        assertTrue(json.contains("\"type\":\"imageUrl\""));
        var restored = TranscriptCodec.decodeMessage(json);
        assertEquals(2, restored.parts().size());
        assertEquals(user, restored);
        assertEquals(url.url().toString(), ((ImageUrlPart) restored.parts().getLast()).url().toString());
        var mixed = Message.user(url, new TextPart("\"多行\n🚀\t"), ImagePart.of("image/png", new byte[]{0, -1, 127}),
                new TextPart("last"), ImagePart.of("image/webp", new byte[]{1}));
        var roundTrip = TranscriptCodec.decodeMessage(TranscriptCodec.encodeMessage(mixed));
        assertEquals(mixed, roundTrip);
        ((ImagePart) roundTrip.parts().get(2)).bytes()[1] = 0;
        assertEquals(mixed, roundTrip);
        assertRoundTrip(new Transcript(List.of(user, Message.assistant("ok"), mixed)));
    }

    private static void assertRoundTrip(Transcript transcript) {
        var json = TranscriptCodec.encode(transcript);
        var restored = TranscriptCodec.decode(new String(json.getBytes(StandardCharsets.UTF_8), StandardCharsets.UTF_8));
        assertEquals(transcript, restored);
        assertEquals(json, TranscriptCodec.encode(restored));
    }

    @Test
    void rejectsNoncanonicalStructureUnknownRolesHiddenFieldsAndInvalidImagesWithoutEchoingData() {
        for (var invalid : List.of("", "null", "[]", "{}", "{\"version\":1.0,\"role\":\"user\",\"content\":\"x\"}",
                "{\"version\":2,\"role\":\"user\",\"content\":\"x\"}", "{\"version\":1,\"version\":1}",
                "{\"version\":1,\"role\":\"USER\",\"content\":\"x\"}", "{\"version\":1,\"role\":\"user\"}",
                "{\"version\":1,\"role\":\"user\",\"content\":\"x\",\"content\":\"y\"}",
                "{\"version\":1,\"role\":\"user\",\"content\":null}",
                "{\"version\":1,\"role\":\"user\",\"content\":\"x\",\"contentParts\":[]}",
                "{\"version\":1,\"role\":\"user\",\"content\":\"x\",\"private-extra\":true}",
                "{\"version\":1,\"role\":\"tool\",\"content\":\"missing id\"}",
                "{\"version\":1,\"role\":\"assistant\",\"content\":\"x\",\"toolCallId\":null}",
                "{\"version\":1,\"role\":\"assistant\",\"toolCalls\":[]}",
                "{\"version\":1,\"role\":\"assistant\",\"toolCalls\":[null]}",
                "{\"version\":1,\"role\":\"assistant\",\"toolCalls\":[{\"id\":\"x\",\"name\":\"n\"}]}",
                "{\"version\":1,\"role\":\"private-secret\",\"content\":\"x\"}",
                "{\"version\":1,\"role\":\"user\",\"content\":\"private-text\"} []",
                "{\"version\":1,\"role\":\"user\",\"content\":\"private-text")) {
            rejectMessage(invalid);
        }
        for (var part : List.of("null", "{}", "{\"type\":\"text\",\"text\":0}",
                "{\"type\":\"imageUrl\",\"url\":\"file:///private-local\"}",
                "{\"type\":\"imageUrl\",\"url\":\"https://private-person@host.invalid/image\"}",
                "{\"type\":\"image\",\"data\":\"private-invalid\",\"mediaType\":\"image/png\"}",
                "{\"type\":\"image\",\"data\":\"AQ\",\"mediaType\":\"image/png\"}",
                "{\"type\":\"image\",\"data\":\"AQ==\",\"mediaType\":\"text/plain\"}",
                "{\"type\":\"image\",\"data\":\"AQ==\",\"mediaType\":\"image/png\",\"url\":\"private-url\"}")) {
            rejectMessage("{\"version\":1,\"role\":\"user\",\"contentParts\":[" + part + "]}");
        }
        rejectMessage(null);
    }

    @Test
    void rejectsPartialToolGroupsCrossedFormatsAndInstructionsInStoredHistory() {
        var one = new ToolCall("first", "a", "{}");
        var two = new ToolCall("second", "b", "{}");
        String assistant = entry(Message.assistant("", List.of(one, two)));
        String first = entry(Message.toolResult("first", "one"));
        String second = entry(Message.toolResult("second", "two"));
        for (var entries : List.of("null", "{}", entry(Message.system("private-system")), assistant, first,
                assistant + "," + second + "," + first, assistant + "," + first + "," + first,
                assistant + "," + first + "," + entry(Message.user("private-data")) + "," + second,
                TranscriptCodec.encodeMessage(Message.user("private-data")))) {
            rejectTranscript("{\"version\":1,\"entries\":[" + entries + "]}");
        }
        rejectTranscript(null);
        rejectTranscript("{\"entries\":[]}");
        rejectTranscript("{\"version\":1,\"entries\":[],\"entries\":[]}");
        rejectTranscript("{\"version\":1,\"entries\":[]} true");
        rejectTranscript("{\"version\":1,\"entries\":[]");
        rejectTranscript(TranscriptCodec.encodeMessage(Message.user("private-value")));
        rejectMessage(TranscriptCodec.encode(new Transcript(List.of())));
    }

    private static String entry(Message message) {
        return TranscriptCodec.encodeMessage(message).replaceFirst("\"version\":1,", "");
    }

    private static void rejectMessage(String json) {
        safe(assertThrows(IllegalArgumentException.class, () -> TranscriptCodec.decodeMessage(json)));
    }

    private static void rejectTranscript(String json) {
        safe(assertThrows(IllegalArgumentException.class, () -> TranscriptCodec.decode(json)));
    }

    private static void safe(IllegalArgumentException error) {
        assertEquals("Invalid transcript data", error.getMessage());
        assertNull(error.getCause());
        assertEquals(0, error.getSuppressed().length);
    }

    @Test
    void utf8PersistencePreservesIndividualUtf16CodeUnitsEvenInRawToolArguments() {
        for (var text : List.of("\ud800", "\udc11", "\ud800🚀\udc00")) {
            var call = new ToolCall("id", "tool", text);
            var history = new Transcript(List.of(Message.user(text), Message.assistant("", List.of(call)),
                    Message.toolResult("id", text)));
            assertRoundTrip(history);
        }
    }

    @Test
    void notificationsAndLegacyVisibilityFlagsCannotTurnIntoStoredInteractions() {
        var visible = Message.user("visible");
        var encoded = TranscriptCodec.encodeMessage(visible);
        assertFalse(encoded.contains("llmVisible"));
        assertFalse(encoded.contains("kind"));
        assertEquals(visible, TranscriptCodec.decodeMessage(encoded));
        for (boolean flag : List.of(true, false)) {
            rejectMessage(encoded.substring(0, encoded.length() - 1) + ",\"llmVisible\":" + flag + "}");
        }
        rejectMessage("{\"version\":1,\"role\":\"note\",\"content\":\"private-note\",\"kind\":\"status\","
                + "\"llmVisible\":false,\"toolCalls\":[null],\"contentParts\":[null]}");
        rejectMessage("{\"version\":1,\"role\":\"note\",\"content\":\"private-note\"}");
        rejectMessage("{\"version\":1,\"role\":\"user\",\"content\":\"hidden\",\"kind\":\"status\"}");
        var entries = new Transcript(List.of(visible));
        assertEquals(entries, TranscriptCodec.decode(TranscriptCodec.encode(entries)));
    }
}
