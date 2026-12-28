package io.github.nondirectional.nonchain.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class ChatModelTest {
    private static final ToolCall A = new ToolCall("a", "first", "{}");
    private static final ToolCall B = new ToolCall("b", "second", "{}");
    private static final JsonSchema SCHEMA = new JsonSchema(Map.of("type", "object"));

    private static class Probe extends AbstractChatModel {
        int dispatches;
        ModelResponse answer = ModelResponse.text("蓝色").withUsage(new TokenUsage(72, 2));

        Probe(ModelCapabilities.Feature... features) {
            super(new ModelConfig("probe", ModelCapabilities.of(1024, 64, features)));
        }

        @Override
        protected ModelResponse doGenerate(ModelRequest request) {
            dispatches++;
            return answer;
        }

        @Override
        protected ModelResponse doStream(ModelRequest request, Consumer<ModelDelta> listener) {
            dispatches++;
            listener.accept(new ModelDelta.Text("蓝"));
            listener.accept(new ModelDelta.Text("色"));
            listener.accept(new ModelDelta.Finished(answer.stopReason()));
            return answer;
        }
    }

    private static ModelRequest imageRequest() {
        return ModelRequest.builder().messages(List.of(Message.user(
                new TextPart("方块是什么颜色？"), ImagePart.of("image/png", new byte[]{1, 2}))))
                .maxOutputTokens(32).build();
    }

    @Test
    void multimodalDeltasMatchTheSynchronousAnswerAndFinalUsage() {
        ChatModel model = new Probe(STREAMING, IMAGES, MULTIPLE_SYSTEM_MESSAGES);
        var request = imageRequest();
        var received = new ArrayList<ModelDelta>();
        var response = model.stream(request, received::add);
        assertEquals(List.of(new ModelDelta.Text("蓝"), new ModelDelta.Text("色"),
                new ModelDelta.Finished(StopReason.STOP)), received);
        assertEquals("蓝色", response.text());
        assertEquals(Optional.of(new TokenUsage(72, 2)), response.usage());
        assertEquals(72, response.usage().orElseThrow().inputTokens());
        assertEquals(2, response.usage().orElseThrow().outputTokens());
        assertEquals(model.generate(request), response);
        assertTrue(model.capabilities().supports(MULTIPLE_SYSTEM_MESSAGES));
        assertEquals(request, model.prepare(request));
    }

    @Test
    void unsupportedFeaturesFailBeforeAnyDispatchOrListener() {
        var probe = new Probe(STREAMING);
        var plain = ModelRequest.user("hi");
        var tool = new ToolSchema("name", "", SCHEMA);
        var inputs = Map.of(
                IMAGES, imageRequest(),
                TOOLS, plain.toBuilder().tools(List.of(tool)).build(),
                STRUCTURED_OUTPUT, plain.toBuilder().outputSchema(SCHEMA).build(),
                MULTIPLE_SYSTEM_MESSAGES, plain.toBuilder().messages(List.of(
                        Message.system("a"), Message.system("b"), Message.user("hi"))).build(),
                PRIVATE_CONTEXT, plain.toBuilder().privateContext(true).build());
        inputs.forEach((feature, request) -> {
            assertEquals(feature, assertThrows(UnsupportedCapabilityException.class,
                    () -> probe.generate(request)).feature());
            assertEquals(feature, assertThrows(UnsupportedCapabilityException.class,
                    () -> probe.stream(request, delta -> fail())).feature());
        });
        assertEquals(0, probe.dispatches);
        var syncOnly = new Probe();
        assertEquals(STREAMING, assertThrows(UnsupportedCapabilityException.class,
                () -> syncOnly.stream(plain, delta -> fail())).feature());
        assertEquals(0, syncOnly.dispatches);
    }

    @Test
    void checksSystemRolesAfterProviderNormalizationWithoutMutatingInput() {
        var messages = List.of(Message.system("first"), Message.system("second"), Message.user("hi"));
        var request = ModelRequest.builder().messages(messages).build();
        var adapted = new Probe() {
            @Override
            protected List<Message> normalizeMessages(List<Message> input) {
                return List.of(input.getFirst(), Message.user(input.get(1).text()), input.getLast());
            }
        };
        assertEquals(Message.Role.USER, adapted.prepare(request).messages().get(1).role());
        assertEquals(Message.Role.SYSTEM, request.messages().get(1).role());
        assertEquals(messages, new Probe(MULTIPLE_SYSTEM_MESSAGES).prepare(request).messages());
    }

    @Test
    void resolvesCapabilitiesAgainWhenNormalizationIntroducesAnImage() {
        var request = ModelRequest.user("text-only input");
        var image = Message.user(ImagePart.of("image/png", new byte[]{1, 2}));
        var unsupported = new Probe(STREAMING) {
            @Override
            protected List<Message> normalizeMessages(List<Message> input) {
                return List.of(image);
            }
        };
        assertEquals(IMAGES, assertThrows(UnsupportedCapabilityException.class,
                () -> unsupported.generate(request)).feature());
        assertEquals(IMAGES, assertThrows(UnsupportedCapabilityException.class,
                () -> unsupported.stream(request, delta -> fail("unexpected delta"))).feature());
        assertEquals(0, unsupported.dispatches);

        var supported = new Probe(IMAGES) {
            @Override
            protected List<Message> normalizeMessages(List<Message> input) {
                return List.of(image);
            }
        };
        assertEquals(List.of(image), supported.prepare(request).messages());
        assertEquals(List.of(Message.user("text-only input")), request.messages());
    }

    @Test
    void rejectsExcessOutputAndMismatchedToolResultsBeforeDispatch() {
        var probe = new Probe(TOOLS, STREAMING);
        var plain = ModelRequest.user("hi");
        var calling = Message.assistant("", List.of(A, B));
        var first = Message.toolResult("a", "1");
        var second = Message.toolResult("b", "2");
        for (var invalid : List.of(List.of(first), List.of(calling), List.of(calling, second, first),
                List.of(calling, first, Message.user("hi")))) {
            var request = plain.toBuilder().messages(invalid).build();
            assertThrows(IllegalArgumentException.class, () -> probe.generate(request));
            assertThrows(IllegalArgumentException.class, () -> probe.stream(request, delta -> fail()));
        }
        var excessive = plain.toBuilder().maxOutputTokens(65).build();
        assertThrows(IllegalArgumentException.class, () -> probe.generate(excessive));
        assertThrows(IllegalArgumentException.class, () -> probe.stream(excessive, delta -> fail()));
        assertEquals(0, probe.dispatches);
        var paired = plain.toBuilder().messages(List.of(calling, first, second)).build();
        assertEquals(probe.answer, probe.generate(paired));
        assertEquals(1, probe.dispatches);
    }

    @Test
    void cancelsBeforeAndDuringPreparationForEitherMode() {
        var cancelled = new AtomicBoolean(true);
        var request = ModelRequest.user("hi").toBuilder().cancellation(cancelled::get).build();
        var probe = new Probe(STREAMING) {
            @Override
            protected List<Message> normalizeMessages(List<Message> messages) {
                cancelled.set(true);
                return messages;
            }
        };
        assertThrows(CancellationException.class, () -> probe.generate(request));
        assertThrows(CancellationException.class, () -> probe.stream(request, delta -> fail()));
        cancelled.set(false);
        assertThrows(CancellationException.class, () -> probe.generate(request));
        cancelled.set(false);
        assertThrows(CancellationException.class, () -> probe.stream(request, delta -> fail()));
        assertEquals(0, probe.dispatches);
    }

    @Test
    void cancellationDuringStreamingExposesOnlyTheAlreadyDeliveredPrefix() {
        var probe = new Probe(STREAMING);
        var cancelled = new AtomicBoolean();
        var request = ModelRequest.user("hi").toBuilder().cancellation(cancelled::get).build();
        var deltas = new ArrayList<ModelDelta>();
        assertThrows(CancellationException.class, () -> probe.stream(request, delta -> {
            deltas.add(delta);
            cancelled.set(true);
        }));
        assertEquals(List.of(new ModelDelta.Text("蓝")), deltas);
        assertEquals(1, probe.dispatches);
    }

    @Test
    void textShortcutNeverPresentsPartialOutputAsComplete() {
        var probe = new Probe();
        probe.answer = new ModelResponse("partial", "", List.of(), StopReason.LENGTH, Optional.empty());
        assertThrows(IllegalStateException.class, () -> probe.chat("hi"));
        assertEquals("partial", probe.generate(ModelRequest.user("hi")).text());
    }
}
