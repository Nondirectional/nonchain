package io.github.nondirectional.nonchain.jtokkit;

import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;
import com.knuddels.jtokkit.api.ModelType;
import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.RequestTokenEstimator;
import io.github.nondirectional.nonchain.model.TextPart;

import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.IntSupplier;

import static java.lang.Math.addExact;

/**
 * Text-only estimate for a chat protocol with function calls. The framing constants approximate
 * protocol overhead. A different wire format or image input needs its own estimator.
 */
public final class JtokkitTokenEstimator implements RequestTokenEstimator {
    private static final EncodingRegistry ENCODINGS = Encodings.newLazyEncodingRegistry();
    private static final long REQUEST = 12;
    private static final long STREAM = 4;
    private static final long MESSAGE = 4;
    private static final long PART = 4;
    private static final long FUNCTION = 8;

    private final Encoding encoding;

    private JtokkitTokenEstimator(Encoding encoding) {
        this.encoding = encoding;
    }

    /** Use cl100k_base, independently of the model's public name. */
    public static JtokkitTokenEstimator defaults() {
        return ofEncoding("cl100k_base");
    }

    public static JtokkitTokenEstimator ofEncoding(String name) {
        var type = EncodingType.fromName(Objects.requireNonNull(name, "name"))
                .orElseThrow(() -> new IllegalArgumentException("Unknown token encoding"));
        return new JtokkitTokenEstimator(ENCODINGS.getEncoding(type));
    }

    /** Select a fixed encoding by a known model name, including for local aliases. */
    public static JtokkitTokenEstimator ofModel(String name) {
        var model = ModelType.fromName(Objects.requireNonNull(name, "name"))
                .orElseThrow(() -> new IllegalArgumentException("Unknown model encoding"));
        return new JtokkitTokenEstimator(ENCODINGS.getEncodingForModel(model));
    }

    /** Resolve the encoding per request. An unknown model name never falls back to another encoding. */
    public static RequestTokenEstimator forActiveModel() {
        return (model, config, request, streaming) ->
                ofModel(config.model()).estimate(model, config, request, streaming);
    }

    /** Count ordinary text, including literal spellings of special tokens. */
    public int countText(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return checkedCount(text.length(), () -> encoding.countTokensOrdinary(text));
    }

    // Byte-pair encoding uses at most three UTF-8 bytes per UTF-16 unit and one token per byte.
    // Jtokkit 1.1 can report zero after its int accumulator wraps in counting-only mode.
    static int checkedCount(int units, IntSupplier counter) {
        if (units > Integer.MAX_VALUE / 3) {
            throw new ArithmeticException("Text too long to count safely");
        }
        int count = counter.getAsInt();
        if (count <= 0 || count > units * 3) {
            throw new ArithmeticException("Unreliable token count");
        }
        return count;
    }

    public long countMessage(Message message) {
        if (message == null) {
            return 0;
        }
        long count = addExact(MESSAGE, countText(message.role().name().toLowerCase(Locale.ROOT)));
        for (var part : message.parts()) {
            if (!(part instanceof TextPart text)) {
                throw new IllegalArgumentException("An image-aware token estimator is required");
            }
            count = addExact(count, PART + countText("text"));
            count = addExact(count, countText(text.value()));
        }
        for (var call : message.toolCalls()) {
            count = addExact(count, FUNCTION + countText("function"));
            count = addExact(count, countText(call.id()));
            count = addExact(count, countText(call.name()));
            count = addExact(count, countText(call.arguments()));
        }
        return addExact(count, countText(message.toolCallId()));
    }

    /** Message costs only, without request, tools or streaming overhead. */
    public long countMessages(List<Message> messages) {
        long count = 0;
        if (messages != null) {
            for (var message : messages) {
                count = addExact(count, countMessage(message));
            }
        }
        return count;
    }

    @Override
    public long estimate(ChatModel model, ModelConfig config, ModelRequest prepared, boolean streaming) {
        long count = addExact(REQUEST + (streaming ? STREAM : 0), countMessages(prepared.messages()));
        for (var tool : prepared.tools()) {
            count = addExact(count, FUNCTION + countText("function"));
            count = addExact(count, countText(SchemaJson.function(tool)));
        }
        if (prepared.outputSchema() != null) {
            count = addExact(count, FUNCTION + countText("json_schema"));
            count = addExact(count, countText(SchemaJson.document(prepared.outputSchema())));
        }
        return count;
    }
}
