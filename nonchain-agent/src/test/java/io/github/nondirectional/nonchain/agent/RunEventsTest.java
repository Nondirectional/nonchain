package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelDelta;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.TokenUsage;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.agent.TraceFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class RunEventsTest {
    @Test
    void modelAndActionEventsAreOrderedCorrelatedAndIndependentOfTracing() {
        for (boolean tracing : List.of(false, true)) {
            var progress = new ArrayList<RunEvent>();
            var store = new InMemoryTraceStore(1);
            var run = run(ScriptedChatModel.of(MORE, DONE), input().onEvent(progress::add).build(),
                    tracing ? Telemetry.metadata(store) : Telemetry.off());
            var result = execute(run, success());
            var id = result.runId();
            assertEquals(List.of(new RunEvent.Started(id),
                    new RunEvent.StepStarted(id, 1), new RunEvent.ModelStarted(id, 1),
                    new RunEvent.ModelFinished(id, 1, StopReason.TOOL_CALLS),
                    new RunEvent.ToolStarted(id, 1, 1),
                    new RunEvent.ToolFinished(id, 1, 1, RunEvent.ToolOutcome.SUCCEEDED),
                    new RunEvent.StepFinished(id, 1, StopReason.TOOL_CALLS),
                    new RunEvent.StepStarted(id, 2), new RunEvent.ModelStarted(id, 2),
                    new RunEvent.ModelFinished(id, 2, StopReason.STOP),
                    new RunEvent.StepFinished(id, 2, StopReason.STOP),
                    new RunEvent.Terminal(id, RunStatus.COMPLETED, 2)), progress);
            assertEquals(tracing, store.find(run.session.key(), id).isPresent());
            assertFalse(progress.toString().contains("sensitive-"));
        }
    }

    @Test
    void aFailedToolReportsOnlyItsOutcomeAndKeepsTheModelParent() {
        var events = new ArrayList<RunEvent>();
        var store = new InMemoryTraceStore(1);
        var run = run(ScriptedChatModel.of(MORE, DONE), input().onEvent(events::add).build(), Telemetry.metadata(store));
        var result = execute(run, ignored -> new ToolDispatcher.Snapshot(List.of(SCHEMA), call -> {
            throw new IllegalArgumentException("sensitive-failure");
        }));
        assertEquals(RunStatus.COMPLETED, result.status());
        assertTrue(events.contains(new RunEvent.ToolFinished(run.id, 1, 1, RunEvent.ToolOutcome.FAILED)));
        var trace = store.find(run.session.key(), run.id).orElseThrow();
        assertEquals(TraceSpan.Outcome.ERROR, trace.spans().get(2).outcome());
        assertEquals(trace.spans().get(1).id(), trace.spans().get(2).parentId());
        assertFalse(TraceCodec.encode(trace).contains("sensitive-"));
        assertFalse(events.toString().contains("sensitive-"));
    }

    @Test
    void modelFailureIsDistinctFromCancellationAndNeverCarriesTheException() {
        for (boolean cancel : List.of(false, true)) {
            var events = new ArrayList<RunEvent>();
            var model = ScriptedChatModel.builder().fail(() -> cancel
                    ? new CancellationException("sensitive-cancel") : new IllegalStateException("sensitive-model")).build();
            var result = AgentRuntime.builder().build().run(spec(model), input().onEvent(events::add).build());
            var id = result.runId();
            var status = cancel ? RunStatus.CANCELLED : RunStatus.FAILED;
            assertEquals(status, result.status());
            assertEquals(List.of(new RunEvent.Started(id), new RunEvent.StepStarted(id, 1),
                    new RunEvent.ModelStarted(id, 1), new RunEvent.ModelFailed(id, 1, cancel),
                    new RunEvent.Terminal(id, status, 0)), events);
            assertFalse(events.toString().contains("sensitive-"));
        }
    }

    @Test
    void progressCallbackCanStillCancelBeforeModelOrToolDispatch() {
        for (boolean beforeTool : List.of(true, false)) {
            var events = new ArrayList<RunEvent>();
            var cancelled = new AtomicBoolean();
            var input = input().cancellation(cancelled::get).onEvent(event -> {
                events.add(event);
                if (beforeTool ? event instanceof RunEvent.ToolStarted : event instanceof RunEvent.ModelStarted) {
                    cancelled.set(true);
                }
            }).build();
            var model = beforeTool ? ScriptedChatModel.of(MORE) : ScriptedChatModel.of();
            var run = run(model, input, Telemetry.off());
            var result = execute(run, ignored -> new ToolDispatcher.Snapshot(List.of(SCHEMA), call -> {
                throw new AssertionError("Cancelled tool must not execute");
            }));
            assertEquals(RunStatus.CANCELLED, result.status());
            if (beforeTool) {
                assertTrue(events.contains(new RunEvent.ToolFinished(run.id, 1, 1, RunEvent.ToolOutcome.CANCELLED)));
            } else {
                assertTrue(events.contains(new RunEvent.ModelFailed(run.id, 1, true)));
            }
            model.assertExhausted();
        }
    }

    @Test
    void completedResponseIsKeptButCancellationPrecedesRedactionAndCompletionEvents() {
        for (var response : List.of(DONE, MORE)) {
            for (boolean tracing : List.of(false, true)) {
                var signal = new AtomicBoolean();
                var release = new CompletableFuture<Void>();
                var model = new AbstractChatModel(new ModelConfig("test",
                        ModelCapabilities.unknown(ModelCapabilities.Feature.TOOLS))) {
                    @Override
                    protected ModelResponse doGenerate(ModelRequest request) {
                        release.orTimeout(5, TimeUnit.SECONDS).join();
                        signal.set(true);
                        return response;
                    }
                };
                var attempts = new ArrayList<Boolean>();
                var store = new InMemoryTraceStore(1);
                var telemetry = tracing ? Telemetry.recording(store, (owner, field, value) -> {
                    signal.set(false);
                    return null;
                }) : Telemetry.off();
                var request = input().cancellation(signal::get).allowContentRecording(true).build();
                var runtime = AgentRuntime.builder().telemetry(telemetry).build();
                var events = new ArrayList<RunEvent>();
                var handle = runtime.start(spec(model), request, events::add);
                handle.subscribe(event -> {
                    if (event instanceof RunEvent.ModelFinished) {
                        signal.set(false);
                        attempts.add(handle.steer("late"));
                        attempts.add(handle.cancel());
                    }
                });
                release.complete(null);
                var result = handle.await();
                assertEquals(List.of(false, false), attempts);
                assertEquals(RunStatus.CANCELLED, result.status());
                assertEquals(1, result.steps().size());
                assertEquals(response.usage(), result.usage());
                checkCancellation(result, events);
                if (!response.toolCalls().isEmpty()) {
                    assertInstanceOf(ToolResult.Cancelled.class, result.steps().getFirst().toolResults().getFirst().result());
                }
            }
        }
    }

    @Test
    void completedToolIsKeptButItsListenerCannotReenableTheNextAction() {
        for (boolean tracing : List.of(false, true)) {
            var signal = new AtomicBoolean();
            var events = new ArrayList<RunEvent>();
            var calls = new ArrayList<String>();
            var reply = ModelResponse.tools(List.of(CALL, new ToolCall("second", "lookup", "{}")))
                    .withUsage(new TokenUsage(8, 4));
            var model = ScriptedChatModel.of(reply, DONE);
            var request = input().cancellation(signal::get).allowContentRecording(true).onEvent(event -> {
                events.add(event);
                if (event instanceof RunEvent.ToolFinished) {
                    signal.set(false);
                }
            }).build();
            var telemetry = tracing ? Telemetry.recording(new InMemoryTraceStore(1), (owner, field, value) -> {
                signal.set(false);
                return null;
            }) : Telemetry.off();
            var run = run(model, request, telemetry);
            var result = execute(run, ignored -> new ToolDispatcher.Snapshot(List.of(SCHEMA), call -> {
                calls.add(call.id());
                signal.set(true);
                return new ToolResult.Success("done");
            }));
            assertEquals(List.of(CALL.id()), calls);
            assertEquals(RunStatus.CANCELLED, result.status());
            assertEquals(1, result.steps().size());
            assertEquals(reply.usage(), result.usage());
            checkCancellation(result, events);
            assertEquals(List.of(new ToolAction(CALL.id(), new ToolResult.Success("done")),
                    new ToolAction("second", new ToolResult.Cancelled())), result.steps().getFirst().toolResults());
        }
    }

    private static void checkCancellation(RunResult result, List<RunEvent> events) {
        assertEquals(new RunEvent.Terminal(result.runId(), RunStatus.CANCELLED, 1), events.getLast());
        assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
    }

    @Test
    void brokenCancellationSourceAtToolAdmissionCannotProduceAnUnpairedFinish() {
        var broken = new AtomicBoolean();
        var events = new ArrayList<RunEvent>();
        var request = input().onEvent(event -> {
            events.add(event);
            if (event instanceof RunEvent.ModelFinished) {
                broken.set(true);
            }
        }).cancellation(() -> {
            if (broken.get()) {
                throw new IllegalStateException("private-signal");
            }
            return false;
        }).build();
        var store = new InMemoryTraceStore(1);
        var run = run(ScriptedChatModel.of(MORE), request, Telemetry.metadata(store));
        var result = execute(run, ignored -> new ToolDispatcher.Snapshot(List.of(SCHEMA), call -> {
            throw new AssertionError("Tool must not execute");
        }));
        assertEquals(RunStatus.FAILED, result.status());
        assertEquals(new RunEvent.Terminal(run.id, RunStatus.FAILED, 1), events.getLast());
        assertEquals(MORE.usage(), result.usage());
        assertEquals(List.of(new ToolAction(CALL.id(), new ToolResult.Failed())),
                result.steps().getFirst().toolResults());
        assertFalse(events.stream().anyMatch(e -> e instanceof RunEvent.ToolStarted || e instanceof RunEvent.ToolFinished));
        assertEquals(2, store.find(run.session.key(), run.id).orElseThrow().spans().size());
        assertFalse(events.toString().contains("private-signal"));
    }

    @Test
    void unreadableSignalAfterResponseKeepsTheCompletedModelAndItsUsage() {
        for (boolean streaming : List.of(false, true)) {
            for (boolean async : List.of(false, true)) {
                var broken = new AtomicBoolean();
                var model = new AbstractChatModel(new ModelConfig("test",
                        ModelCapabilities.unknown(ModelCapabilities.Feature.STREAMING))) {
                    @Override
                    protected ModelResponse doGenerate(ModelRequest request) {
                        broken.set(true);
                        return DONE;
                    }

                    @Override
                    protected ModelResponse doStream(ModelRequest request, Consumer<ModelDelta> output) {
                        output.accept(new ModelDelta.Text(DONE.text()));
                        return doGenerate(request);
                    }
                };
                var store = new InMemoryTraceStore(1);
                var events = new ArrayList<RunEvent>();
                var errors = new ArrayList<RuntimeException>();
                var request = input().cancellation(() -> {
                    if (broken.getAndSet(false)) {
                        throw new IllegalStateException("private-signal");
                    }
                    return false;
                }).onEvent(events::add);
                if (streaming) {
                    request.onText(ignored -> {});
                }
                var runtime = AgentRuntime.builder().telemetry(Telemetry.metadata(store))
                        .diagnostics((id, error) -> errors.add(error)).build();
                var spec = spec(model);
                var input = request.build();
                var result = async ? runtime.start(spec, input, ignored -> {}).await() : runtime.run(spec, input);
                assertEquals(RunStatus.FAILED, result.status());
                assertEquals(DONE.usage(), result.usage());
                assertEquals(DONE.text(), result.output());
                assertEquals(1, result.steps().size());
                assertEquals(1, errors.size());
                assertTrue(events.contains(new RunEvent.ModelFinished(result.runId(), 1, StopReason.STOP)));
                assertFalse(events.stream().anyMatch(RunEvent.ModelFailed.class::isInstance));
                assertEquals(new RunEvent.Terminal(result.runId(), RunStatus.FAILED, 1), events.getLast());
                var trace = store.find(SessionKey.of(spec, input), result.runId()).orElseThrow();
                assertEquals(TraceSpan.Outcome.OK, trace.spans().getLast().outcome());
                assertEquals(TraceSpan.Outcome.ERROR, trace.spans().getFirst().outcome());
                assertFalse(TraceCodec.encode(trace).contains("private-signal"));
            }
        }
    }

    @Test
    void unreadableSignalAfterToolKeepsItsSuccessAndBlocksTheNextAction() {
        var broken = new AtomicBoolean();
        var invocations = new ArrayList<String>();
        var events = new ArrayList<RunEvent>();
        var store = new InMemoryTraceStore(1);
        var response = ModelResponse.tools(List.of(CALL, new ToolCall("second", "lookup", "{}")))
                .withUsage(new TokenUsage(8, 4));
        var request = input().onEvent(events::add).cancellation(() -> {
            if (broken.getAndSet(false)) {
                throw new IllegalStateException("private-signal");
            }
            return false;
        }).build();
        var run = run(ScriptedChatModel.of(response), request, Telemetry.metadata(store));
        var result = execute(run, ignored -> new ToolDispatcher.Snapshot(List.of(SCHEMA), call -> {
            invocations.add(call.id());
            broken.set(true);
            return new ToolResult.Success("committed");
        }));
        assertEquals(List.of(CALL.id()), invocations);
        assertEquals(RunStatus.FAILED, result.status());
        assertEquals(response.usage(), result.usage());
        assertEquals(List.of(new ToolAction(CALL.id(), new ToolResult.Success("committed")),
                new ToolAction("second", new ToolResult.Failed())), result.steps().getFirst().toolResults());
        assertTrue(events.contains(new RunEvent.ToolFinished(run.id, 1, 1, RunEvent.ToolOutcome.SUCCEEDED)));
        assertEquals(1, events.stream().filter(RunEvent.ToolStarted.class::isInstance).count());
        assertEquals(1, events.stream().filter(RunEvent.ToolFinished.class::isInstance).count());
        assertEquals(new RunEvent.Terminal(run.id, RunStatus.FAILED, 1), events.getLast());
        var trace = store.find(run.session.key(), run.id).orElseThrow();
        assertEquals(TraceSpan.Outcome.OK, trace.spans().getLast().outcome());
        assertEquals(TraceSpan.Outcome.ERROR, trace.spans().getFirst().outcome());
        assertFalse(TraceCodec.encode(trace).contains("private-signal"));
    }

    @Test
    void transientSignalFailureAtToolStartStopsTheWholeGroup() {
        var broken = new AtomicBoolean();
        var events = new ArrayList<RunEvent>();
        var request = input().onEvent(event -> {
            events.add(event);
            if (event instanceof RunEvent.ToolStarted started && started.position() == 1) {
                broken.set(true);
            }
        }).cancellation(() -> {
            if (broken.getAndSet(false)) {
                throw new IllegalStateException("private-signal");
            }
            return false;
        }).build();
        var reply = ModelResponse.tools(List.of(CALL, new ToolCall("second", "lookup", "{}")));
        var model = ScriptedChatModel.of(reply, DONE);
        var invocations = new ArrayList<String>();
        var run = run(model, request, Telemetry.off());
        var result = execute(run, ignored -> new ToolDispatcher.Snapshot(List.of(SCHEMA), call -> {
            invocations.add(call.id());
            return new ToolResult.Success("done");
        }));
        assertTrue(invocations.isEmpty());
        assertEquals(1, model.callCount());
        assertEquals(1, result.steps().size());
        assertEquals(2, result.steps().getFirst().toolResults().size());
        assertTrue(result.steps().getFirst().toolResults().stream()
                .allMatch(action -> action.result() instanceof ToolResult.Failed));
        assertEquals(new RunEvent.Terminal(run.id, RunStatus.FAILED, 1), events.getLast());
        assertEquals(1, events.stream().filter(RunEvent.ToolStarted.class::isInstance).count());
        assertEquals(1, events.stream().filter(RunEvent.ToolFinished.class::isInstance).count());
    }

    @Test
    void brokenSignalFirstReadByAnAdapterIsFailureEvenWhenTheAdapterStopsCooperatively() {
        for (boolean streaming : List.of(false, true)) {
            var broken = new AtomicBoolean();
            var signalError = new IllegalStateException("private-host-signal");
            var model = ScriptedChatModel.builder().respond(call -> {
                broken.set(true);
                call.request().throwIfCancelled();
                return DONE;
            }).build();
            var events = new ArrayList<RunEvent>();
            var errors = new ArrayList<RuntimeException>();
            var request = input().onEvent(events::add).cancellation(() -> {
                if (broken.getAndSet(false)) {
                    throw signalError;
                }
                return false;
            });
            if (streaming) {
                request.onText(ignored -> {});
            }
            try (var app = AgentRuntime.builder().diagnostics((id, e) -> errors.add(e)).build()) {
                var result = app.run(spec(model), request.build());
                assertEquals(RunStatus.FAILED, result.status());
                assertTrue(result.steps().isEmpty());
                assertEquals(List.of(signalError), errors);
                assertTrue(events.contains(new RunEvent.ModelFailed(result.runId(), 1, false)));
                assertEquals(new RunEvent.Terminal(result.runId(), RunStatus.FAILED, 0), events.getLast());
                assertFalse(events.toString().contains("private-"));
                model.assertExhausted();
            }
        }
    }
}
