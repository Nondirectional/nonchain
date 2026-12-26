package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static org.junit.jupiter.api.Assertions.*;

class SingleStepTest {
    private static final RunIdentity ALICE = new RunIdentity("private-tenant", "private-alice");
    private final AgentRuntime runtime = AgentRuntime.builder().build();

    private static RunRequest request() {
        return RunRequest.builder().identity(ALICE).sessionId("private-home").input("private-input").build();
    }

    @Test
    void capturesWindowUnknownUsageAndOnlyModelVisibleMessages() {
        var model = ScriptedChatModel.builder()
                .config(new ModelConfig("fixture", ModelCapabilities.of(8192, 1024)))
                .reply(ModelResponse.text("private-answer")).build();
        var spec = AgentSpec.builder().name("private-agent").model(model).instructions("trusted").build();
        var result = runtime.run(spec, request());
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals("private-answer", result.output());
        assertEquals(OptionalLong.of(8192), result.contextWindow());
        assertEquals(Optional.empty(), result.usage());
        assertTrue(result.failure().isEmpty());
        assertEquals(1, result.steps().size());
        var step = result.steps().getFirst();
        assertEquals(1, step.number());
        assertEquals(result.output(), step.response().text());
        assertEquals(List.of(Message.system("trusted"), Message.user("private-input")),
                model.calls().getFirst().request().messages());
        assertFalse(step.toString().contains("private-"));
        assertFalse(result.toString().contains("private-"));
        assertThrows(UnsupportedOperationException.class, result.steps()::clear);
        model.assertExhausted();
    }

    @Test
    void customPreparationCannotBypassPrivateCapabilityOrReplaceTheCancellationSignal() {
        var plain = ModelCapabilities.unknown();
        var capable = ModelCapabilities.unknown(ModelCapabilities.Feature.PRIVATE_CONTEXT);
        verifyPreparation(plain, plain, false, UnaryOperator.identity(), false);
        verifyPreparation(plain, capable, false, UnaryOperator.identity(), false);
        verifyPreparation(capable, plain, false, UnaryOperator.identity(), false);
        verifyPreparation(capable, capable, false, r -> r.toBuilder().privateContext(false).build(), false);
        verifyPreparation(capable, capable, false, r -> ModelRequest.builder().messages(r.messages())
                .privateContext(true).build(), false);
        verifyPreparation(capable, capable, false, r -> r.toBuilder().build(), true);
        verifyPreparation(capable, ModelCapabilities.of(2048, 128, ModelCapabilities.Feature.PRIVATE_CONTEXT),
                false, UnaryOperator.identity(), true);
    }

    @Test
    void validatesCapabilitiesAgainWhenPreparationIntroducesImagesOrExtraSystemMessages() {
        var plain = ModelCapabilities.unknown(ModelCapabilities.Feature.PRIVATE_CONTEXT);
        var images = ModelCapabilities.unknown(ModelCapabilities.Feature.PRIVATE_CONTEXT,
                ModelCapabilities.Feature.IMAGES);
        UnaryOperator<ModelRequest> addImage = r -> r.toBuilder().messages(List.of(
                Message.user(ImagePart.of("image/png", new byte[]{2})))).build();
        verifyPreparation(plain, plain, false, addImage, false);
        verifyPreparation(images, plain, false, addImage, false);
        verifyPreparation(plain, images, false, addImage, false);
        verifyPreparation(images, images, false, addImage, true);
        verifyPreparation(plain, plain, false, r -> r.toBuilder().messages(List.of(
                Message.system("first"), Message.system("second"), Message.user("hi"))).build(), false);
        var restricted = ModelCapabilities.of(1024, 32, ModelCapabilities.Feature.PRIVATE_CONTEXT);
        verifyPreparation(plain, restricted, false, r -> r.toBuilder().maxOutputTokens(33).build(), false);
    }

    @Test
    void preparationCannotIntroduceActionsOrChangeTheOutputContract() {
        var all = ModelCapabilities.unknown(ModelCapabilities.Feature.values());
        var schema = new JsonSchema(Map.of("type", "object"));
        verifyPreparation(all, all, false, r -> r.toBuilder().tools(List.of(
                new ToolSchema("extra", "extra", schema))).build(), false);
        verifyPreparation(all, all, false, r -> r.toBuilder().outputSchema(schema).build(), false);
        verifyPreparation(all, all, false, r -> r.toBuilder().messages(List.of(
                Message.toolResult("id", "extra"))).build(), false);
    }

    @Test
    void customImageModelsNeedBothConfiguredAndPublishedImageSupport() {
        var plain = ModelCapabilities.unknown();
        var images = ModelCapabilities.unknown(ModelCapabilities.Feature.IMAGES);
        verifyPreparation(images, plain, true, UnaryOperator.identity(), false);
        verifyPreparation(plain, images, true, UnaryOperator.identity(), false);
        verifyPreparation(images, images, true, UnaryOperator.identity(), true);
    }

    private void verifyPreparation(ModelCapabilities configured, ModelCapabilities published, boolean image,
                                   UnaryOperator<ModelRequest> prepare, boolean allowed) {
        var sent = new AtomicInteger();
        var cancelled = new AtomicBoolean();
        ChatModel custom = new ChatModel() {
            @Override
            public ModelConfig config() {
                return new ModelConfig("custom", configured);
            }

            @Override
            public ModelCapabilities capabilities() {
                return published;
            }

            @Override
            public ModelRequest prepare(ModelRequest request) {
                return prepare.apply(request);
            }

            @Override
            public ModelResponse generate(ModelRequest request) {
                sent.incrementAndGet();
                assertEquals(!image, request.privateContext());
                cancelled.set(true);
                assertTrue(request.cancellation().isCancelled());
                cancelled.set(false);
                return ModelResponse.text("ok");
            }

            @Override
            public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> listener) {
                throw new AssertionError("Unexpected stream");
            }
        };
        var spec = AgentSpec.builder().name("agent").model(custom).build();
        var input = image ? Message.user(ImagePart.of("image/png", new byte[]{1})) : Message.user("private-input");
        var request = RunRequest.builder().identity(ALICE).sessionId("home")
                .input(input).privateContext(!image).cancellation(cancelled::get).build();
        var result = runtime.run(spec, request);
        assertEquals(allowed ? RunStatus.COMPLETED : RunStatus.FAILED, result.status());
        assertEquals(allowed ? 1 : 0, result.steps().size());
        assertEquals(allowed ? 1 : 0, sent.get());
        assertEquals(published.contextWindow(), result.contextWindow());
    }

    @Test
    void rejectsUnrelatedHistoryAndDoesNotReadItInTheNextRun() {
        var model = ScriptedChatModel.of(ModelResponse.text("ok"), ModelResponse.text("next"));
        var spec = AgentSpec.builder().name("private-agent").model(model).build();
        var input = request();
        var wrong = new SessionKey(new RunIdentity("private-tenant", "other"), spec.name(), input.sessionId());
        var history = new Transcript(List.of(Message.user("prior"), Message.assistant("previous")));
        assertThrows(IllegalArgumentException.class, () -> new Run(spec, input, new Session(wrong, 4, history)));
        assertEquals(0, model.callCount());
        var session = new Session(SessionKey.of(spec, input), 4, history);
        var first = new RunEngine().execute(new Run(spec, input, session));
        assertEquals(RunStatus.COMPLETED, first.status());
        assertEquals(List.of(Message.user("prior"), Message.assistant("previous"), input.input()),
                model.calls().getFirst().request().messages());
        var next = runtime.run(spec, input);
        assertEquals(List.of(input.input()), model.calls().getLast().request().messages());
        assertNotEquals(first.runId(), next.runId());
        assertEquals(2, session.transcript().entries().size());
    }

    @Test
    void preservesPartialOutputButNeverReportsIncompleteResponsesAsSuccess() {
        for (var reason : List.of(StopReason.LENGTH, StopReason.CONTENT_FILTER, StopReason.OTHER)) {
            var response = new ModelResponse("partial", "", List.of(), reason,
                    Optional.of(new TokenUsage(8, 2)));
            var spec = AgentSpec.builder().name("agent").model(ScriptedChatModel.of(response)).build();
            var result = runtime.run(spec, request());
            assertEquals(RunStatus.FAILED, result.status());
            assertEquals(RunFailure.INCOMPLETE_RESPONSE, result.failure().orElseThrow());
            assertEquals("partial", result.output());
            assertEquals(response.usage(), result.usage());
            assertEquals(reason, result.steps().getFirst().response().stopReason());
        }
    }

    @Test
    void neverExecutesAnUndeclaredAction() {
        var tool = ModelResponse.tools(List.of(new ToolCall("1", "never", "private-arguments")));
        var model = ScriptedChatModel.of(tool, ModelResponse.text("no access"));
        var spec = AgentSpec.builder().name("agent").model(model).build();
        var result = runtime.run(spec, request());
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals(new ToolResult.Denied(ToolResult.DenialCode.TOOL_NOT_AVAILABLE),
                result.steps().getFirst().toolResults().getFirst().result());
        assertEquals(Message.toolResult("1", "TOOL_NOT_AVAILABLE"),
                model.calls().getLast().request().messages().getLast());
        model.assertExhausted();
        assertFalse(result.toString().contains("private-"));
    }

    @Test
    void cancellationAndModelErrorsHaveIndependentRunIdsWithoutDiagnostics() {
        var model = ScriptedChatModel.builder()
                .fail(() -> new IllegalArgumentException("private-diagnostic"))
                .reply(ModelResponse.text("recovered")).build();
        var spec = AgentSpec.builder().name("agent").model(model).build();
        var cancelled = new AtomicBoolean();
        var request = RunRequest.builder().identity(ALICE).sessionId("same").input("hello")
                .cancellation(cancelled::get).build();
        cancelled.set(true);
        var stopped = runtime.run(spec, request);
        assertEquals(RunStatus.CANCELLED, stopped.status());
        assertTrue(stopped.steps().isEmpty());
        assertTrue(stopped.failure().isEmpty());
        assertEquals(0, model.callCount());
        var failed = runtime.run(spec, request());
        assertEquals(RunStatus.FAILED, failed.status());
        assertEquals(RunFailure.MODEL_ERROR, failed.failure().orElseThrow());
        assertTrue(failed.output().isEmpty());
        assertTrue(failed.steps().isEmpty());
        assertTrue(failed.usage().isEmpty());
        assertFalse(failed.toString().contains("private-"));
        assertNotEquals(stopped.runId(), failed.runId());
        var success = runtime.run(spec, request());
        assertEquals("recovered", success.output());
        assertNotEquals(failed.runId(), success.runId());
        model.assertExhausted();
    }

    @Test
    void resultRequiresATerminalStatusAndMatchingFailure() {
        var result = runtime.run(AgentSpec.builder().name("a")
                .model(ScriptedChatModel.of(ModelResponse.text("ok"))).build(), request());
        for (var status : List.of(RunStatus.PENDING, RunStatus.RUNNING, RunStatus.WAITING_APPROVAL, RunStatus.FAILED)) {
            assertThrows(IllegalArgumentException.class, () -> new RunResult(result.runId(), status,
                    "", List.of(), Optional.empty(), OptionalLong.empty(), Optional.empty()));
        }
        assertThrows(IllegalArgumentException.class, () -> new RunResult(result.runId(), RunStatus.COMPLETED,
                "", List.of(), Optional.empty(), OptionalLong.empty(), Optional.of(RunFailure.MODEL_ERROR)));
    }
}
