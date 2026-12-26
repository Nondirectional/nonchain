package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ContentPart;
import io.github.nondirectional.nonchain.model.ImagePart;
import io.github.nondirectional.nonchain.model.ImageUrlPart;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.TextPart;
import io.github.nondirectional.nonchain.model.ToolCall;

import java.io.IOException;
import java.net.URI;
import java.util.Base64;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/**
 * Versioned JSON for raw interactions. Protect the encoded content as carefully as the session itself.
 * The format version is independent of the session's optimistic concurrency version.
 */
public final class TranscriptCodec {
    private static final long VERSION = 1;

    private TranscriptCodec() {}

    public static String encode(Transcript transcript) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("version", VERSION);
        fields.put("entries", transcript.entries().stream().map(TranscriptCodec::message).toList());
        return StoredJson.write(fields);
    }

    /** Validate the entire transcript, including the order and completeness of tool result groups. */
    public static Transcript decode(String json) {
        try {
            var fields = envelope(json);
            var entries = (List<?>) fields.remove("entries");
            finish(fields);
            return new Transcript(entries.stream().map(TranscriptCodec::parseMessage).toList());
        } catch (RuntimeException | IOException malformed) {
            throw invalid();
        }
    }

    /** Encode one message, including a standalone instruction or one part of a tool group. */
    public static String encodeMessage(Message message) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("version", VERSION);
        fields.putAll(message(message));
        return StoredJson.write(fields);
    }

    /** Always construct a Transcript before using decoded messages as session history. */
    public static Message decodeMessage(String json) {
        try {
            return parseMessage(envelope(json));
        } catch (RuntimeException | IOException malformed) {
            throw invalid();
        }
    }

    private static Map<String, Object> message(Message message) {
        var fields = new LinkedHashMap<String, Object>();
        fields.put("role", message.role().name().toLowerCase(Locale.ROOT));
        if (message.parts().size() == 1 && message.parts().getFirst() instanceof TextPart text) {
            fields.put("content", text.value());
        } else if (!message.parts().isEmpty()) {
            fields.put("contentParts", message.parts().stream().map(TranscriptCodec::part).toList());
        }
        if (!message.toolCalls().isEmpty()) {
            fields.put("toolCalls", message.toolCalls().stream().map(TranscriptCodec::call).toList());
        }
        if (message.toolCallId() != null) {
            fields.put("toolCallId", message.toolCallId());
        }
        return fields;
    }

    private static Map<String, String> part(ContentPart part) {
        var fields = new LinkedHashMap<String, String>();
        switch (part) {
            case TextPart text -> {
                fields.put("type", "text");
                fields.put("text", text.value());
            }
            case ImageUrlPart image -> {
                fields.put("type", "imageUrl");
                fields.put("url", image.url().toString());
            }
            case ImagePart image -> {
                fields.put("type", "image");
                fields.put("mediaType", image.mediaType());
                fields.put("data", Base64.getEncoder().encodeToString(image.bytes()));
            }
        }
        return fields;
    }

    private static Map<String, String> call(ToolCall call) {
        var fields = new LinkedHashMap<String, String>();
        fields.put("id", call.id());
        fields.put("name", call.name());
        fields.put("arguments", call.arguments());
        return fields;
    }

    private static Map<?, ?> envelope(String json) throws IOException {
        var fields = new LinkedHashMap<>((Map<?, ?>) StoredJson.read(json));
        if (!Long.valueOf(VERSION).equals(fields.remove("version"))) {
            throw invalid();
        }
        return fields;
    }

    private static Message parseMessage(Object data) {
        var fields = new LinkedHashMap<>((Map<?, ?>) data);
        var role = switch (text(fields, "role")) {
            case "user" -> Message.Role.USER;
            case "assistant" -> Message.Role.ASSISTANT;
            case "tool" -> Message.Role.TOOL;
            case "system" -> Message.Role.SYSTEM;
            default -> throw invalid();
        };
        List<ContentPart> parts = List.of();
        if (fields.containsKey("content")) {
            parts = List.of(new TextPart(text(fields, "content")));
        } else if (fields.containsKey("contentParts")) {
            parts = array(fields, "contentParts").stream().map(TranscriptCodec::parsePart).toList();
        }
        List<ToolCall> calls = fields.containsKey("toolCalls")
                ? array(fields, "toolCalls").stream().map(TranscriptCodec::parseCall).toList() : List.of();
        String callId = fields.containsKey("toolCallId") ? text(fields, "toolCallId") : null;
        finish(fields);
        return new Message(role, parts, calls, callId);
    }

    private static ContentPart parsePart(Object data) {
        var fields = new LinkedHashMap<>((Map<?, ?>) data);
        ContentPart part = switch (text(fields, "type")) {
            case "text" -> new TextPart(text(fields, "text"));
            case "imageUrl" -> new ImageUrlPart(URI.create(text(fields, "url")));
            case "image" -> {
                String encoded = text(fields, "data");
                byte[] bytes = Base64.getDecoder().decode(encoded);
                if (!Base64.getEncoder().encodeToString(bytes).equals(encoded)) {
                    throw invalid();
                }
                yield ImagePart.of(text(fields, "mediaType"), bytes);
            }
            default -> throw invalid();
        };
        finish(fields);
        return part;
    }

    private static ToolCall parseCall(Object data) {
        var fields = new LinkedHashMap<>((Map<?, ?>) data);
        var call = new ToolCall(text(fields, "id"), text(fields, "name"), text(fields, "arguments"));
        finish(fields);
        return call;
    }

    private static String text(Map<?, ?> fields, String key) {
        return (String) Objects.requireNonNull(fields.remove(key));
    }

    private static List<?> array(Map<?, ?> fields, String key) {
        if (!(fields.remove(key) instanceof List<?> array) || array.isEmpty()) {
            throw invalid();
        }
        return array;
    }

    private static void finish(Map<?, ?> fields) {
        if (!fields.isEmpty()) {
            throw invalid();
        }
    }

    private static IllegalArgumentException invalid() {
        return new IllegalArgumentException("Invalid transcript data");
    }
}
