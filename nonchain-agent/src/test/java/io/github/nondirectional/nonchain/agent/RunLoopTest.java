package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.FakeTool;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class RunLoopTest {
    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(new RunIdentity("test", "alice")).sessionId("home").input("ask");
    }

    private static ToolSchema schema(String name) {
        return new ToolSchema(name, "fixture", new JsonSchema(Map.of("type", "object")));
    }

    private static RunRequest input(boolean streaming, List<RunEvent> events, StringBuilder text) {
        var builder = request().onEvent(events::add);
        return (streaming ? builder.onText(text::append) : builder).build();
    }

    private static RunResult run(AgentSpec spec, RunRequest request, ToolDispatcher tools) {
        var session = Session.empty(SessionKey.of(spec, request));
        return new RunEngine(tools, (id, e) -> fail(e)).execute(new Run(spec, request, session));
    }

    @Test
    void directRepliesHaveTheSameStepsAndDefaultsWithOrWithoutDeltas() {
        for (boolean streaming : List.of(false, true)) {
            var reply = new ModelResponse("answer", "secret-thinking", List.of(), StopReason.STOP,
                    Optional.of(new TokenUsage(5, 1)));
            var model = ScriptedChatModel.builder().reply(reply, List.of(
                    new ModelDelta.Text("an"), new ModelDelta.Thinking("secret-thinking"),
                    new ModelDelta.Text("swer"), new ModelDelta.Finished(StopReason.STOP))).build();
            var spec = AgentSpec.builder().name("assistant").model(model).build();
            assertEquals(10, spec.maxSteps());
            assertEquals(3, spec.graceTurns());
            var events = new ArrayList<RunEvent>();
            var text = new StringBuilder();
            var result = AgentRuntime.builder().build().run(spec, input(streaming, events, text));
            assertEquals("answer", result.output());
            assertEquals(streaming ? "answer" : "", text.toString());
            assertEquals(reply.usage(), result.usage());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of(new Step(1, reply, List.of())), result.steps());
            var id = result.runId();
            assertEquals(List.of(new RunEvent.Started(id), new RunEvent.StepStarted(id, 1),
                    new RunEvent.ModelStarted(id, 1), new RunEvent.ModelFinished(id, 1, StopReason.STOP),
                    new RunEvent.StepFinished(id, 1, StopReason.STOP),
                    new RunEvent.Terminal(id, RunStatus.COMPLETED, 1)), events);
            assertEquals(List.of(Message.user("ask")), model.calls().getFirst().request().messages());
            assertEquals(streaming, model.calls().getFirst().streaming());
            model.assertExhausted();
        }
    }

    @Test
    void feedsSingleToolIntoTheNextRequestWithTheOriginalCallId() {
        for (boolean streaming : List.of(false, true)) {
            var call = new ToolCall("w", "weather", "{\"city\":\"杭州\"}");
            var tool = new FakeTool(schema("weather"), c -> "22 ℃");
            var first = ModelResponse.tools(List.of(call)).withUsage(new TokenUsage(9, 2));
            var model = ScriptedChatModel.of(first, ModelResponse.text("杭州现在 22 ℃").withUsage(new TokenUsage(14, 1)));
            var spec = AgentSpec.builder().name("assistant").instructions("trusted").model(model).build();
            var text = new StringBuilder();
            var result = run(spec, input(streaming, new ArrayList<>(), text), run ->
                    new ToolDispatcher.Snapshot(List.of(tool.schema()),
                            c -> new ToolResult.Success(tool.execute(c).text())));
            assertEquals("杭州现在 22 ℃", result.output());
            assertEquals(streaming ? result.output() : "", text.toString());
            assertEquals(Optional.of(new TokenUsage(23, 3)), result.usage());
            assertEquals(List.of(call), tool.calls());
            assertEquals(List.of(new ToolAction("w", new ToolResult.Success("22 ℃"))),
                    result.steps().getFirst().toolResults());
            assertEquals(List.of(Message.system("trusted"), Message.user("ask"), first.asMessage(),
                    Message.toolResult("w", "22 ℃")), model.calls().getLast().request().messages());
            assertTrue(model.calls().stream().allMatch(c -> c.streaming() == streaming));
            model.assertExhausted();
        }
    }

    @Test
    void snapshotsVisibleToolsEachRoundAndCompletesGroupsBeforeSendingMoreMessages() {
        for (boolean streaming : List.of(false, true)) {
            var a = new ToolCall("second", "a", "secret");
            var b = new ToolCall("first", "b", "{}");
            var hidden = new ToolCall("hidden", "hidden", "{}");
            var removed = new ToolCall("later", "a", "{}");
            var first = new ModelResponse("working", "secret", List.of(a, hidden, b), StopReason.TOOL_CALLS,
                    Optional.of(new TokenUsage(3, 1)));
            var next = ModelResponse.tools(List.of(removed));
            var model = ScriptedChatModel.of(first, next, ModelResponse.text("done").withUsage(new TokenUsage(7, 1)));
            var seen = new ArrayList<ToolCall>();
            var discoveryCount = new AtomicInteger();
            var spec = AgentSpec.builder().name("assistant").model(model).instructions("trusted").build();
            var text = new StringBuilder();
            var events = new ArrayList<RunEvent>();
            var result = run(spec, input(streaming, events, text), run -> {
                var visible = discoveryCount.incrementAndGet() == 1 ? List.of(schema("a"), schema("b"))
                        : List.of(schema("b"));
                return new ToolDispatcher.Snapshot(visible, call -> {
                    seen.add(call);
                    if (call.equals(b)) {
                        throw new IllegalStateException("secret");
                    }
                    return new ToolResult.Success("TOOL_NOT_AVAILABLE");
                });
            });
            assertEquals(List.of(a, b), seen);
            assertEquals(3, discoveryCount.get());
            assertEquals(List.of(schema("a"), schema("b")), model.calls().getFirst().request().tools());
            assertEquals(List.of(schema("b")), model.calls().getLast().request().tools());
            assertEquals(List.of(Message.system("trusted"), Message.user("ask"), first.asMessage(),
                    Message.toolResult("second", "TOOL_NOT_AVAILABLE"),
                    Message.toolResult("hidden", "TOOL_NOT_AVAILABLE"),
                    Message.toolResult("first", "TOOL_FAILED"), next.asMessage(),
                    Message.toolResult("later", "TOOL_NOT_AVAILABLE")), model.calls().getLast().request().messages());
            assertEquals(List.of(1, 2, 3), result.steps().stream().map(Step::number).toList());
            var actions = result.steps().getFirst().toolResults();
            assertInstanceOf(ToolResult.Success.class, actions.get(0).result());
            assertInstanceOf(ToolResult.Denied.class, actions.get(1).result());
            assertInstanceOf(ToolResult.Failed.class, actions.get(2).result());
            assertInstanceOf(ToolResult.Denied.class, result.steps().get(1).toolResults().getFirst().result());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals("done", result.output());
            assertEquals(streaming ? "workingdone" : "", text.toString());
            assertTrue(result.usage().isEmpty());
            assertFalse(events.toString().contains("secret"));
            assertTrue(model.calls().stream().allMatch(c -> c.streaming() == streaming));
            model.assertExhausted();
        }
    }

    @Test
    void overflowingUsageDoesNotDropStepsOrProduceNegativeTotals() {
        var calls = ModelResponse.tools(List.of(new ToolCall("t", "a", "{}")));
        var model = ScriptedChatModel.of(calls.withUsage(new TokenUsage(Long.MAX_VALUE, 0)),
                ModelResponse.text("done").withUsage(new TokenUsage(0, 1)));
        var result = AgentRuntime.builder().build().run(AgentSpec.builder().name("a").model(model).build(),
                request().build());
        assertEquals(RunStatus.COMPLETED, result.status());
        assertTrue(result.usage().isEmpty());
        assertEquals(2, result.steps().size());
        assertEquals(Long.MAX_VALUE, result.steps().getFirst().response().usage().orElseThrow().inputTokens());
        model.assertExhausted();
    }

    @Test
    void streamingRequiresConfiguredAndAdvertisedSupportBeforeSending() {
        for (boolean config : List.of(false, true)) {
            for (boolean published : List.of(false, true)) {
                var count = new AtomicInteger();
                var supported = ModelCapabilities.unknown(ModelCapabilities.Feature.STREAMING);
                var unsupported = ModelCapabilities.unknown();
                var model = new ChatModel() {
                    public ModelConfig config() {
                        return new ModelConfig("fixture", config ? supported : unsupported);
                    }

                    public ModelCapabilities capabilities() {
                        return published ? supported : unsupported;
                    }

                    public ModelResponse generate(ModelRequest q) {
                        throw new AssertionError("No synchronous fallback");
                    }

                    public ModelResponse stream(ModelRequest q, Consumer<ModelDelta> listener) {
                        count.incrementAndGet();
                        return ModelResponse.text("done");
                    }
                };
                var result = AgentRuntime.builder().build().run(AgentSpec.builder().name("a").model(model).build(),
                        request().onText(ignored -> {}).build());
                assertEquals(config && published ? RunStatus.COMPLETED : RunStatus.FAILED, result.status());
                assertEquals(config && published ? 1 : 0, count.get());
            }
        }
    }

    @Test
    void requestCapturesBudgetAndChannelsIndependently() {
        var events = new ArrayList<RunEvent>();
        var builder = request().modelCallBudget(0).onEvent(events::add);
        var first = builder.build();
        var second = builder.modelCallBudget(1).onText(ignored -> {}).onEvent(ignored -> {}).build();
        assertFalse(first.streaming());
        assertTrue(second.streaming());
        assertEquals(0, first.modelCallBudget());
        assertEquals(1, second.modelCallBudget());
        assertThrows(IllegalArgumentException.class, () -> request().modelCallBudget(-1).build());
        assertThrows(NullPointerException.class, () -> request().onText(null));
        assertThrows(NullPointerException.class, () -> request().onEvent(null));
        var id = RunId.create();
        first.events().accept(new RunEvent.Started(id));
        assertEquals(List.of(new RunEvent.Started(id)), events);
        assertThrows(IllegalArgumentException.class, () -> new RunEvent.Terminal(id, RunStatus.RUNNING, 0));
        assertThrows(IllegalArgumentException.class, () -> new RunEvent.StepStarted(id, 0));
    }

    @Test
    void snapshotsPairedActionsAndRedactsTheirContent() {
        var response = ModelResponse.tools(List.of(new ToolCall("secret-id", "fake", "secret-args")));
        var action = new ToolAction("secret-id", new ToolResult.Success("secret-data"));
        var actions = new ArrayList<>(List.of(action));
        var step = new Step(1, response, actions);
        actions.clear();
        assertEquals(List.of(action), step.toolResults());
        assertThrows(UnsupportedOperationException.class, step.toolResults()::clear);
        assertFalse(step.toString().contains("secret"));
        assertFalse(action.toString().contains("secret"));
        assertEquals(Message.toolResult("secret-id", "secret-data"), action.asMessage());
        assertThrows(IllegalArgumentException.class, () -> new Step(1, response, List.of(
                new ToolAction("other", new ToolResult.Failed()))));
        assertThrows(IllegalArgumentException.class, () -> new Step(1, response, List.of(action, action)));
        assertThrows(IllegalArgumentException.class, () -> new Step(1, response, List.of()));
    }
}
