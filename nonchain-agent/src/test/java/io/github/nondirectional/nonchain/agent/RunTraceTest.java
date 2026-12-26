package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.TraceFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class RunTraceTest {
    @Test
    void oneRootOwnsBothModelCallsAndTheFirstOwnsTheTool() {
        var store = new InMemoryTraceStore(2);
        var run = run(ScriptedChatModel.of(MORE, DONE), input().build(), Telemetry.metadata(store));
        var result = execute(run, success());
        var trace = store.find(run.session.key(), result.runId()).orElseThrow();
        assertEquals(RunStatus.COMPLETED, trace.status());
        assertEquals(List.of(TraceSpan.Kind.RUN, TraceSpan.Kind.MODEL, TraceSpan.Kind.TOOL, TraceSpan.Kind.MODEL),
                trace.spans().stream().map(TraceSpan::kind).toList());
        assertEquals(List.of(0L, 1L, 2L, 1L), trace.spans().stream().map(TraceSpan::parentId).toList());
        assertEquals(List.of(0, 1, 1, 2), trace.spans().stream().map(TraceSpan::step).toList());
        assertTrue(trace.spans().stream().allMatch(s -> s.outcome() == TraceSpan.Outcome.OK));
        assertEquals(8L, trace.spans().get(1).attributes().get("inputTokens"));
        assertEquals(2L, trace.spans().getFirst().attributes().get("steps"));
        var encoded = TraceCodec.encode(trace);
        assertFalse(encoded.contains("sensitive-"));
        assertEquals(trace, TraceCodec.decode(encoded));
    }

    @Test
    void noRecorderStillHasAnIdAndNoActiveScopeInModelOrCallbacks() {
        var active = new AtomicReference<Optional<TraceContext>>();
        var model = ScriptedChatModel.builder().respond(call -> {
            active.set(TraceContext.current());
            return DONE;
        }).build();
        var events = new ArrayList<Optional<TraceContext>>();
        var result = AgentRuntime.builder().build().run(spec(model),
                input().onEvent(e -> events.add(TraceContext.current())).build());
        assertNotNull(result.runId());
        assertEquals(Optional.empty(), active.get());
        assertFalse(events.isEmpty());
        assertTrue(events.stream().allMatch(Optional::isEmpty));
        assertTrue(TraceContext.current().isEmpty());
    }

    @Test
    void failuresAndCancellationsIncludeMetadataAndExactlyOneTreeBeforeTerminalDelivery() {
        for (boolean cancel : List.of(true, false)) {
            for (boolean tracing : List.of(true, false)) {
                var store = new InMemoryTraceStore(1);
                var model = ScriptedChatModel.builder().fail(() -> new IllegalArgumentException("sensitive-error"))
                        .build();
                var seen = new ArrayList<Integer>();
                var request = input().cancellation(() -> cancel).onEvent(event -> {
                    if (event instanceof RunEvent.Terminal) {
                        seen.add(store.size());
                    }
                }).build();
                var runtime = AgentRuntime.builder().telemetry(tracing ? Telemetry.metadata(store) : Telemetry.off()).build();
                var result = runtime.run(spec(model), request);
                assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.FAILED, result.status());
                assertNotNull(result.runId());
                assertEquals(List.of(tracing ? 1 : 0), seen);
                assertEquals(cancel ? 0 : 1, model.callCount());
                if (tracing) {
                    var trace = store.find(SessionKey.of(spec(model), request), result.runId()).orElseThrow();
                    assertEquals(result.status(), trace.status());
                    assertEquals(result.failure(), trace.failure());
                    assertEquals(cancel ? 1 : 2, trace.spans().size());
                    assertEquals(cancel ? TraceSpan.Outcome.CANCELLED : TraceSpan.Outcome.ERROR,
                            trace.spans().getLast().outcome());
                    assertFalse(TraceCodec.encode(trace).contains("sensitive-"));
                }
            }
        }
    }

    @Test
    void aCancellationObservedDuringModelFailureSurvivesAListenerResettingTheSignal() {
        for (boolean async : List.of(false, true)) {
            for (boolean streaming : List.of(false, true)) {
                for (boolean tracing : List.of(false, true)) {
                    var signal = new AtomicBoolean();
                    var model = ScriptedChatModel.builder().respond(call -> {
                        signal.set(true);
                        throw new IllegalStateException("sensitive-failure");
                    }).build();
                    var store = new InMemoryTraceStore(1);
                    var events = new ArrayList<RunEvent>();
                    var diagnostics = new ArrayList<RuntimeException>();
                    var builder = input().cancellation(signal::get).onEvent(event -> {
                        events.add(event);
                        if (event instanceof RunEvent.ModelFailed) {
                            signal.set(false);
                        }
                    });
                    if (streaming) {
                        builder.onText(ignored -> {});
                    }
                    var request = builder.build();
                    var spec = spec(model);
                    var runtime = AgentRuntime.builder()
                            .diagnostics((id, error) -> diagnostics.add(error))
                            .telemetry(tracing ? Telemetry.metadata(store) : Telemetry.off()).build();
                    var result = async ? runtime.start(spec, request, ignored -> {}).await()
                            : runtime.run(spec, request);
                    assertFalse(signal.get());
                    assertTrue(events.contains(new RunEvent.ModelFailed(result.runId(), 1, true)));
                    assertEquals(RunStatus.CANCELLED, result.status());
                    assertEquals(new RunEvent.Terminal(result.runId(), RunStatus.CANCELLED, 0), events.getLast());
                    assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
                    assertTrue(diagnostics.isEmpty());
                    assertEquals(tracing ? 1 : 0, store.size());
                    if (tracing) {
                        var trace = store.find(SessionKey.of(spec, request), result.runId()).orElseThrow();
                        assertEquals(RunStatus.CANCELLED, trace.status());
                        assertEquals(2, trace.spans().size());
                        assertTrue(trace.spans().stream().allMatch(s -> s.outcome() == TraceSpan.Outcome.CANCELLED));
                    }
                }
            }
        }
    }

    @Test
    void modelCancellationClosesControlBeforeNotifyingListeners() {
        var release = new CompletableFuture<Void>();
        var model = ScriptedChatModel.builder().respond(call -> {
            release.orTimeout(5, TimeUnit.SECONDS).join();
            throw new CancellationException("sensitive-cancellation");
        }).build();
        var attempts = new ArrayList<Boolean>();
        var handle = AgentRuntime.builder().build().start(spec(model), input().build(), ignored -> {});
        handle.subscribe(event -> {
            if (event instanceof RunEvent.ModelFailed failed && failed.cancelled()) {
                attempts.add(handle.steer("late"));
                attempts.add(handle.cancel());
            }
        });
        release.complete(null);
        assertEquals(RunStatus.CANCELLED, handle.await().status());
        assertEquals(List.of(false, false), attempts);
    }
}
