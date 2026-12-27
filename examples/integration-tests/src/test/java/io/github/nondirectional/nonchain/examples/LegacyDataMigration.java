package io.github.nondirectional.nonchain.examples;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.nondirectional.nonchain.agent.SessionKey;
import io.github.nondirectional.nonchain.agent.SessionStore;
import io.github.nondirectional.nonchain.agent.Transcript;
import io.github.nondirectional.nonchain.agent.TranscriptCodec;
import io.github.nondirectional.nonchain.model.Message;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/** Offline example for synthetic, host-reviewed 0.x text and tool rows. Never run tools from an export. */
final class LegacyDataMigration {
    private static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .disable(StreamReadFeature.INCLUDE_SOURCE_IN_LOCATION)
            .build()).enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);

    private LegacyDataMigration() {}

    record Export(String sourceId, List<String> rows) {
        Export {
            if (sourceId == null || sourceId.isBlank()) throw rejected();
            rows = List.copyOf(rows);
        }

        @Override
        public String toString() {
            return "Export[redacted]";
        }
    }

    enum Visibility { DECLARED_VISIBLE, CONFIRMED_MISSING, UNRESOLVED }

    record ReviewedRow(String original, Visibility visibility) {
        ReviewedRow {
            Objects.requireNonNull(original);
            Objects.requireNonNull(visibility);
        }

        @Override
        public String toString() {
            return "ReviewedRow[redacted]";
        }
    }

    /** The host obtains this decision independently. Never construct it from the incoming batch. */
    record Review(String sourceId, SessionKey target, List<ReviewedRow> rows) {
        Review {
            if (sourceId == null || sourceId.isBlank()) throw rejected();
            Objects.requireNonNull(target);
            rows = List.copyOf(rows);
        }

        @Override
        public String toString() {
            return "Review[redacted]";
        }
    }

    /** Import once into an unused destination. A conflict or lost receipt requires reconciliation by the host. */
    static long importInto(SessionStore store, SessionKey target, Export batch, Review review) {
        if (review == null || batch == null || !review.target().equals(target)
                || !review.sourceId().equals(batch.sourceId()) || batch.rows().isEmpty()
                || review.rows().size() != batch.rows().size()) {
            throw rejected();
        }
        var entries = new ArrayList<Message>();
        Transcript transcript;
        try {
            for (int i = 0; i < batch.rows().size(); i++) {
                entries.add(decode(batch.rows().get(i), review.rows().get(i)));
            }
            transcript = new Transcript(entries);
        } catch (IOException | IllegalArgumentException invalid) {
            throw rejected();
        }
        long version = store.append(target, 0, transcript.entries());
        if (version != 1) throw new IllegalStateException("Unexpected import receipt");
        return version;
    }

    private static Message decode(String raw, ReviewedRow checked) throws IOException {
        if (!checked.original().equals(raw) || !(JSON.readTree(raw) instanceof ObjectNode entry)) {
            throw rejected();
        }
        var flag = entry.remove("llmVisible");
        boolean approved = switch (checked.visibility()) {
            case DECLARED_VISIBLE -> flag != null && flag.isBoolean() && flag.booleanValue();
            case CONFIRMED_MISSING -> flag == null;
            case UNRESOLVED -> false;
        };
        if (!approved || entry.properties().stream().anyMatch(f -> !supported(f.getKey(), f.getValue()))) {
            throw rejected();
        }

        // The codec checks roles, required fields and the tool call schema for this subset.
        entry.put("version", 1);
        return TranscriptCodec.decodeMessage(JSON.writeValueAsString(entry));
    }

    // Check original token types before encoding. An overflowing number can serialize as "Infinity".
    private static boolean supported(String field, JsonNode value) {
        return switch (field) {
            case "role", "content", "toolCallId" -> value.isTextual();
            case "toolCalls" -> value.isArray() && value.valueStream().allMatch(call ->
                    call.isObject() && call.valueStream().allMatch(JsonNode::isTextual));
            default -> false;
        };
    }

    private static IllegalArgumentException rejected() {
        return new IllegalArgumentException("Legacy export rejected");
    }
}
