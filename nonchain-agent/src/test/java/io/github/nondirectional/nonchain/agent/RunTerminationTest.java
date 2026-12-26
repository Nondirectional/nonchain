package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class RunTerminationTest {
    private static final String PRIVATE = "private-diagnostic";
    private static final TokenUsage USAGE = new TokenUsage(8, 2);
    private static final ModelResponse DONE = ModelResponse.text("done").withUsage(USAGE);
    private static final ModelResponse MORE = new ModelResponse("partial", "",
            List.of(new ToolCall("t", "act", "{}")), StopReason.TOOL_CALLS, Optional.of(USAGE));
    private static final AgentRuntime RUNTIME = AgentRuntime.builder().build();

    private static final class Observation {
        final List<RunEvent> events = new ArrayList<>();
        final StringBuilder text = new StringBuilder();
        final RunRequest.Builder request = RunRequest.builder()
                .identity(new RunIdentity("tenant", "alice")).sessionId("home").input("ask").onEvent(events::add);

        Observation(boolean streaming) {
            if (streaming) {
                request.onText(text::append);
            }
        }

        void check(RunResult result, RunStatus expected, int completed) {
            assertEquals(expected, result.status());
            assertEquals(completed, result.steps().size());
            assertEquals(new RunEvent.Started(result.runId()), events.getFirst());
            assertEquals(1, events.stream().filter(RunEvent.Started.class::isInstance).count());
            assertEquals(completed, events.stream().filter(RunEvent.StepFinished.class::isInstance).count());
            assertTrue(events.stream().allMatch(event -> event.runId().equals(result.runId())));
            assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
            assertEquals(new RunEvent.Terminal(result.runId(), expected, completed), events.getLast());
            assertEquals(expected == RunStatus.FAILED, result.failure().isPresent());
            assertFalse(events.toString().contains(PRIVATE));
            assertFalse(result.toString().contains(PRIVATE));
        }
    }

    private static AgentSpec agent(ChatModel model, int steps, int grace) {
        return AgentSpec.builder().name("assistant").model(model).maxSteps(steps).graceTurns(grace).build();
    }

    @Test
    void canFinishOnTheLastPermittedStepIncludingTheFinalGraceTurn() {
        for (boolean streaming : List.of(false, true)) {
            for (int grace : List.of(0, 1, 3)) {
                var script = ScriptedChatModel.builder();
                for (int i = 0; i < grace + 1; i++) {
                    script.reply(MORE);
                }
                var model = script.reply(DONE).build();
                var observation = new Observation(streaming);
                int limit = grace + 2;
                var request = observation.request.modelCallBudget(limit).build();
                var result = RUNTIME.run(agent(model, 2, grace), request);
                observation.check(result, RunStatus.COMPLETED, limit);
                assertEquals("done", result.output());
                assertEquals(new TokenUsage(8L * limit, 2L * limit), result.usage().orElseThrow());
                assertEquals(OptionalLong.of(8192), result.contextWindow());
                checkGraceMessages(model);
                model.assertExhausted();
            }
        }
    }

    @Test
    void retainingPartialOutputNeverTurnsAStepLimitIntoSuccess() {
        for (boolean streaming : List.of(false, true)) {
            for (int grace : List.of(0, 2)) {
                var script = ScriptedChatModel.builder().reply(MORE);
                for (int i = 0; i < grace + 1; i++) {
                    script.reply(ModelResponse.tools(MORE.toolCalls()).withUsage(USAGE));
                }
                var model = script.build();
                var observation = new Observation(streaming);
                var result = RUNTIME.run(agent(model, 2, grace), observation.request.modelCallBudget(2 + grace).build());
                observation.check(result, RunStatus.STEP_LIMIT_REACHED, 2 + grace);
                assertEquals("partial", result.output());
                assertEquals(streaming ? "partial" : "", observation.text.toString());
                assertEquals(OptionalLong.of(8192), result.contextWindow());
                checkGraceMessages(model);
                model.assertExhausted();
            }
        }
    }

    private static void checkGraceMessages(ScriptedChatModel model) {
        var wrapUp = Message.user("已达轮数上限，请立即收尾输出最终结果。");
        for (var call : model.calls()) {
            var messages = call.request().messages();
            assertEquals(call.number() > 2 ? 1 : 0, messages.stream().filter(wrapUp::equals).count());
            if (call.number() == 3) {
                assertEquals(wrapUp, messages.getLast());
                assertEquals(Message.toolResult("t", "TOOL_NOT_AVAILABLE"), messages.get(messages.size() - 2));
            }
        }
    }

    @Test
    void publicWindowIsRetainedEvenWhenTheConfigurationFails() {
        var model = new ChatModel() {
            public ModelCapabilities capabilities() {
                return ModelCapabilities.of(8192, 1024, ModelCapabilities.Feature.STREAMING);
            }

            public ModelConfig config() {
                throw new IllegalStateException(PRIVATE);
            }

            public ModelResponse generate(ModelRequest request) {
                throw new AssertionError("Unexpected send");
            }

            public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> output) {
                throw new AssertionError("Unexpected stream");
            }
        };
        for (boolean streaming : List.of(false, true)) {
            var observation = new Observation(streaming);
            var result = RUNTIME.run(agent(model, 2, 0), observation.request.build());
            observation.check(result, RunStatus.FAILED, 0);
            assertEquals(OptionalLong.of(8192), result.contextWindow());
            assertEquals(RunFailure.MODEL_ERROR, result.failure().orElseThrow());
        }
    }

    @Test
    void zeroBudgetDoesNotDependOnTheModelBeingAvailable() {
        var model = new ChatModel() {
            public ModelConfig config() {
                throw new IllegalStateException(PRIVATE);
            }

            public ModelResponse generate(ModelRequest request) {
                throw new AssertionError("Unexpected send");
            }

            public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> output) {
                throw new AssertionError("Unexpected stream");
            }
        };
        for (boolean streaming : List.of(false, true)) {
            var observation = new Observation(streaming);
            var request = observation.request.modelCallBudget(0).build();
            var result = RUNTIME.run(agent(model, 2, 0), request);
            observation.check(result, RunStatus.BUDGET_EXCEEDED, 0);
            assertTrue(result.contextWindow().isEmpty());
            assertEquals(2, observation.events.size());
        }
    }

    @Test
    void exhaustedBudgetPreventsTheNextCallAndEvenTheFirstWhenZero() {
        for (boolean streaming : List.of(false, true)) {
            for (int budget : List.of(0, 1, 2)) {
                var script = ScriptedChatModel.builder();
                for (int i = 0; i < budget; i++) {
                    script.reply(MORE);
                }
                var model = script.build();
                var observation = new Observation(streaming);
                var result = RUNTIME.run(agent(model, 1, 2), observation.request.modelCallBudget(budget).build());
                observation.check(result, RunStatus.BUDGET_EXCEEDED, budget);
                assertEquals(budget, observation.events.stream().filter(RunEvent.StepStarted.class::isInstance).count());
                assertEquals(budget == 0 ? "" : "partial", result.output());
                assertEquals(budget == 0, result.usage().isEmpty());
                model.assertExhausted();
            }
        }
    }

    @Test
    void cancellationBeforeDuringAndAfterAStepPreventsFurtherRequests() {
        for (boolean streaming : List.of(false, true)) {
            for (int at : List.of(0, 1, 2)) {
                var cancelled = new AtomicBoolean(at == 0);
                var model = at == 2 ? ScriptedChatModel.of(MORE) : ScriptedChatModel.of();
                var observation = new Observation(streaming);
                var request = observation.request.cancellation(cancelled::get).onEvent(event -> {
                    observation.events.add(event);
                    if ((at == 1 && event instanceof RunEvent.StepStarted)
                            || (at == 2 && event instanceof RunEvent.StepFinished)) {
                        cancelled.set(true);
                    }
                }).build();
                var result = RUNTIME.run(agent(model, 3, 1), request);
                observation.check(result, RunStatus.CANCELLED, at == 2 ? 1 : 0);
                assertEquals(at == 2 ? Optional.of(USAGE) : Optional.empty(), result.usage());
                model.assertExhausted();
            }
        }
    }

    @Test
    void cancellingFromAChunkRetainsJustThatPrefixAndDoesNotCompleteTheStep() {
        var model = ScriptedChatModel.builder().reply(DONE, List.of(new ModelDelta.Text("first"),
                new ModelDelta.Text("second"), new ModelDelta.Finished(StopReason.STOP))).build();
        var cancelled = new AtomicBoolean();
        var observation = new Observation(true);
        var request = observation.request.cancellation(cancelled::get).onText(text -> {
            observation.text.append(text);
            cancelled.set(true);
        }).build();
        var result = RUNTIME.run(agent(model, 1, 0), request);
        observation.check(result, RunStatus.CANCELLED, 0);
        assertEquals("first", result.output());
        assertEquals("first", observation.text.toString());
        assertTrue(result.usage().isEmpty());
        model.assertExhausted();
    }

    @Test
    void cancellationBetweenActionsPreservesTheFirstResultAndSkipsTheSecondHandler() {
        var calls = List.of(new ToolCall("1", "act", "{}"), new ToolCall("2", "act", "{}"));
        var model = ScriptedChatModel.of(ModelResponse.tools(calls).withUsage(USAGE));
        var cancelled = new AtomicBoolean();
        var invocations = new AtomicInteger();
        var schema = new ToolSchema("act", "fixture", new JsonSchema(Map.of("type", "object")));
        ToolDispatcher tools = run -> new ToolDispatcher.Snapshot(List.of(schema), call -> {
            invocations.incrementAndGet();
            cancelled.set(true);
            return new ToolResult.Success("first");
        });
        var observation = new Observation(false);
        var request = observation.request.cancellation(cancelled::get).build();
        var spec = agent(model, 1, 1);
        var run = new Run(spec, request, Session.empty(SessionKey.of(spec, request)));
        var result = new RunEngine(tools, (id, e) -> fail(e)).execute(run);
        observation.check(result, RunStatus.CANCELLED, 1);
        assertEquals(1, invocations.get());
        assertEquals(List.of(new ToolAction("1", new ToolResult.Success("first")),
                new ToolAction("2", new ToolResult.Cancelled())), result.steps().getFirst().toolResults());
        model.assertExhausted();
    }

    @Test
    void failureKeepsCompletedStepsAndOnlyReportsTheCauseToTrustedNonprivateDiagnostics() {
        for (boolean streaming : List.of(false, true)) {
            for (boolean privateRun : List.of(false, true)) {
                var cause = new IllegalStateException(PRIVATE);
                var model = ScriptedChatModel.builder().reply(MORE).fail(() -> cause,
                        new ModelDelta.Thinking(PRIVATE), new ModelDelta.Text("prefix")).build();
                var observation = new Observation(streaming);
                var reportedId = new AtomicReference<RunId>();
                var reportedCause = new AtomicReference<RuntimeException>();
                var runtime = AgentRuntime.builder().diagnostics((id, failure) -> {
                    reportedId.set(id);
                    reportedCause.set(failure);
                    throw new IllegalArgumentException(PRIVATE);
                }).build();
                var request = observation.request.privateContext(privateRun).build();
                var result = runtime.run(agent(model, 2, 0), request);
                observation.check(result, RunStatus.FAILED, 1);
                assertEquals(RunFailure.MODEL_ERROR, result.failure().orElseThrow());
                assertEquals(streaming ? "prefix" : "partial", result.output());
                assertEquals(streaming ? "partialprefix" : "", observation.text.toString());
                assertEquals(MORE, result.steps().getFirst().response());
                assertTrue(result.usage().isEmpty());
                assertEquals(OptionalLong.of(8192), result.contextWindow());
                assertEquals(privateRun ? null : result.runId(), reportedId.get());
                assertSame(privateRun ? null : cause, reportedCause.get());
                model.assertExhausted();
            }
        }
    }

    @Test
    void interruptedResponsesAreFailuresEvenAfterTextOrAnEarlyFinishDelta() {
        for (boolean streaming : List.of(false, true)) {
            var incomplete = new ModelResponse("truncated", "", List.of(), StopReason.LENGTH, Optional.of(USAGE));
            var model = ScriptedChatModel.builder().reply(incomplete, List.of(new ModelDelta.Text("truncated"),
                    new ModelDelta.Finished(StopReason.STOP))).build();
            var observation = new Observation(streaming);
            var result = RUNTIME.run(agent(model, 1, 0), observation.request.build());
            observation.check(result, RunStatus.FAILED, 1);
            assertEquals(RunFailure.INCOMPLETE_RESPONSE, result.failure().orElseThrow());
            assertEquals("truncated", result.output());
            assertEquals(Optional.of(USAGE), result.usage());
            model.assertExhausted();
        }
    }

    @Test
    void preparationFailureAfterAToolRetainsReportedUsageAndNeverSendsTheBrokenGroup() {
        for (boolean streaming : List.of(false, true)) {
            var model = new ChatModel() {
                int sent;

                public ModelConfig config() {
                    return new ModelConfig("fixture", ModelCapabilities.unknown(ModelCapabilities.Feature.values()));
                }

                public ModelRequest prepare(ModelRequest request) {
                    if (sent == 0) {
                        return request;
                    }
                    var messages = new ArrayList<>(request.messages());
                    messages.add(messages.size() - 1, Message.user("invalid interleaving"));
                    return request.toBuilder().messages(messages).build();
                }

                public ModelResponse generate(ModelRequest request) {
                    sent++;
                    return MORE;
                }

                public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> output) {
                    return generate(request);
                }
            };
            var observation = new Observation(streaming);
            var result = RUNTIME.run(agent(model, 2, 0), observation.request.build());
            observation.check(result, RunStatus.FAILED, 1);
            assertEquals(1, model.sent);
            assertEquals(Optional.of(USAGE), result.usage());
        }
    }

    @Test
    void rechecksPublishedAndConfiguredCapabilitiesWhenTheyChangeBetweenStepsOrDuringPreparation() {
        for (boolean streaming : List.of(false, true)) {
            for (boolean configured : List.of(false, true)) {
                for (boolean duringPreparation : List.of(false, true)) {
                    for (var revoked : List.of(ModelCapabilities.Feature.PRIVATE_CONTEXT,
                            ModelCapabilities.Feature.TOOLS, ModelCapabilities.Feature.STREAMING)) {
                        if (!streaming && revoked == ModelCapabilities.Feature.STREAMING) {
                            continue;
                        }
                        checkRevocation(streaming, configured, duringPreparation, revoked);
                    }
                }
            }
        }
    }

    private static void checkRevocation(boolean streaming, boolean configured, boolean duringPreparation,
                                        ModelCapabilities.Feature revoked) {
        var all = ModelCapabilities.of(8192, 2048, ModelCapabilities.Feature.values());
        var remaining = java.util.EnumSet.allOf(ModelCapabilities.Feature.class);
        remaining.remove(revoked);
        var narrowed = ModelCapabilities.of(4096, 1024, remaining.toArray(ModelCapabilities.Feature[]::new));
        var model = new ChatModel() {
            int sent;
            boolean restricted;

            public ModelConfig config() {
                return new ModelConfig("fixture", configured && restricted ? narrowed : all);
            }

            public ModelCapabilities capabilities() {
                return !configured && restricted ? narrowed : all;
            }

            public ModelRequest prepare(ModelRequest q) {
                if (duringPreparation && sent == 1) {
                    restricted = true;
                }
                return q;
            }

            public ModelResponse generate(ModelRequest q) {
                if (!duringPreparation) {
                    restricted = true;
                }
                return ++sent == 1 ? MORE : DONE;
            }

            public ModelResponse stream(ModelRequest q, Consumer<ModelDelta> output) {
                return generate(q);
            }
        };
        var diagnostics = new AtomicInteger();
        var runtime = AgentRuntime.builder().diagnostics((id, failure) -> diagnostics.incrementAndGet()).build();
        var observation = new Observation(streaming);
        var result = runtime.run(agent(model, 2, 0), observation.request.privateContext(true).build());
        assertEquals(1, model.sent, () -> "revoked=" + revoked + ", configured=" + configured
                + ", duringPreparation=" + duringPreparation + ", streaming=" + streaming);
        observation.check(result, RunStatus.FAILED, 1);
        assertEquals(Optional.of(USAGE), result.usage());
        assertEquals(OptionalLong.of(configured ? 8192 : 4096), result.contextWindow());
        assertEquals(0, diagnostics.get());
    }

    @Test
    void anEmptyLastAnswerOnlyReplacesThePreviousTextWhenCompletionSucceeds() {
        for (boolean streaming : List.of(false, true)) {
            for (boolean cancel : List.of(true, false)) {
                var signal = new AtomicBoolean();
                var observation = new Observation(streaming);
                var model = ScriptedChatModel.of(MORE, ModelResponse.text(""));
                var request = observation.request.cancellation(signal::get).onEvent(event -> {
                    observation.events.add(event);
                    if (cancel && event instanceof RunEvent.StepFinished step && step.number() == 2) {
                        signal.set(true);
                    }
                }).build();
                var result = RUNTIME.run(agent(model, 2, 0), request);
                observation.check(result, cancel ? RunStatus.CANCELLED : RunStatus.COMPLETED, 2);
                assertEquals(cancel ? "partial" : "", result.output());
                model.assertExhausted();
            }
        }
    }

    @Test
    void cannotDispatchTheSameRunTwice() {
        var model = ScriptedChatModel.of(DONE);
        var spec = agent(model, 1, 0);
        var observation = new Observation(false);
        var request = observation.request.build();
        var run = new Run(spec, request, Session.empty(SessionKey.of(spec, request)));
        var engine = new RunEngine();
        var result = engine.execute(run);
        assertThrows(IllegalStateException.class, () -> engine.execute(run));
        observation.check(result, RunStatus.COMPLETED, 1);
        model.assertExhausted();
    }

    @Test
    void failingListenersCannotChangeAResultOrTriggerAnotherTermination() {
        var model = ScriptedChatModel.of(DONE);
        var observation = new Observation(true);
        var request = observation.request.onText(text -> {
            throw new IllegalStateException(PRIVATE);
        }).onEvent(event -> {
            observation.events.add(event);
            throw new IllegalStateException(PRIVATE);
        }).build();
        var result = RUNTIME.run(agent(model, 1, 0), request);
        observation.check(result, RunStatus.COMPLETED, 1);
        assertEquals("done", result.output());
        assertEquals(Optional.of(USAGE), result.usage());
        model.assertExhausted();
    }
}
