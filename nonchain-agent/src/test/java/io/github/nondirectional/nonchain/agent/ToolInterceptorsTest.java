package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static org.junit.jupiter.api.Assertions.*;

class ToolInterceptorsTest {
    private record Read(String path) {}

    private static final ToolCall CALL = new ToolCall("a", "read", "{\"path\":\"private-input\"}");
    private static final RunIdentity ALICE = new RunIdentity("org", "alice");

    private static AgentRuntime.Builder allowed() {
        return AgentRuntime.builder().authorization(access -> true);
    }

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(ALICE).sessionId("shared").input("go");
    }

    private static AgentSpec spec(ScriptedChatModel model, Tool.Handler<Read, String> handler) {
        return AgentSpec.builder().name("bot").model(model)
                .tools(Tool.define("read", "read", Read.class, String.class, handler)).build();
    }

    private record Outcome(ToolResult result, List<RunEvent> events, TraceSpan span, String recorded) {}

    private static Outcome invoke(AgentRuntime.Builder runtime, Tool.Handler<Read, String> handler, boolean streaming) {
        var events = new ArrayList<RunEvent>();
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(CALL)), ModelResponse.text("done"));
        var spec = spec(model, handler);
        var input = request().onEvent(events::add).allowContentRecording(true);
        if (streaming) {
            input.onText(ignored -> {});
        }
        var request = input.build();
        var store = new InMemoryTraceStore(1);
        var recorded = new ArrayList<String>();
        var errors = new ArrayList<RuntimeException>();
        try (var app = runtime.telemetry(Telemetry.recording(store, (owner, field, text) -> {
            recorded.add(text);
            return text;
        })).diagnostics((id, error) -> errors.add(error)).build()) {
            var handle = app.start(spec, request, ignored -> {});
            var run = handle.await();
            assertEquals(RunStatus.COMPLETED, run.status());
            assertEquals("done", run.output());
            assertTrue(model.calls().stream().allMatch(c -> c.streaming() == streaming));
            model.assertExhausted();
            var action = run.steps().getFirst().toolResults().getFirst();
            assertEquals("a", action.callId());
            assertEquals(action.asMessage(), model.calls().getLast().request().messages().getLast());
            var replay = new ArrayList<RunEvent>();
            handle.subscribe(replay::add).close();
            assertEquals(events, replay);
            assertFalse(events.toString().contains("private-"));
            assertTrue(errors.isEmpty());
            var trace = store.find(SessionKey.of(spec, request), run.runId()).orElseThrow();
            var tools = trace.spans().stream().filter(s -> s.kind() == TraceSpan.Kind.TOOL).toList();
            assertEquals(1, tools.size());
            return new Outcome(action.result(), events, tools.getFirst(), recorded + TraceCodec.encode(trace));
        }
    }

    private static void checkEvents(Outcome outcome, RunEvent.ToolOutcome expected) {
        var events = outcome.events();
        var id = events.getFirst().runId();
        assertEquals(List.of(new RunEvent.ToolStarted(id, 1, 1)),
                events.stream().filter(RunEvent.ToolStarted.class::isInstance).toList());
        assertEquals(List.of(new RunEvent.ToolFinished(id, 1, 1, expected)),
                events.stream().filter(RunEvent.ToolFinished.class::isInstance).toList());
        assertTrue(events.stream().noneMatch(RunEvent.ToolDenied.class::isInstance));
    }

    @Test
    void guardsAndTransformationsUseTheSameNormalizedAccessInOrder() {
        for (boolean streaming : List.of(false, true)) {
            var order = new ArrayList<String>();
            var observed = new ArrayList<ToolAccess>();
            var app = allowed().onToolAttempt(access -> {
                observed.add(access);
                order.add("attempt");
            }).beforeToolCall(access -> {
                observed.add(access);
                return order.add("first");
            }).beforeToolCall(access -> order.add("second")).afterToolCall((access, result) -> {
                observed.add(access);
                order.add("mask");
                return new ToolResult.Success(result.content().substring(0, 3));
            }).afterToolCall((access, result) -> {
                order.add("upper");
                return new ToolResult.Success(result.content().toUpperCase(java.util.Locale.ROOT));
            });
            var outcome = invoke(app, (context, data) -> {
                order.add("handler");
                return "abc-private-result";
            }, streaming);
            assertEquals(List.of("attempt", "first", "second", "handler", "mask", "upper"), order);
            assertEquals(3, observed.size());
            assertSame(observed.getFirst(), observed.get(1));
            assertSame(observed.getFirst(), observed.get(2));
            var access = observed.getFirst();
            assertEquals(ALICE, access.context().identity());
            assertEquals(Map.of("path", "private-input"), access.arguments());
            assertThrows(UnsupportedOperationException.class, access.arguments()::clear);
            assertEquals(new ToolResult.Success("ABC"), outcome.result());
            checkEvents(outcome, RunEvent.ToolOutcome.SUCCEEDED);
            assertEquals(TraceSpan.Outcome.OK, outcome.span().outcome());
            assertTrue(outcome.recorded().contains("ABC"));
            assertFalse(outcome.recorded().contains("private-result"));
        }
    }

    @Test
    void transformationsReceiveTheBoundBusinessValuesAndCanProvideAnExplicitFallback() {
        record Trimmed(String path) {
            Trimmed {
                path = path.strip();
            }
        }
        var seen = new ArrayList<Map<String, Object>>();
        var tool = Tool.define("read", "read", Trimmed.class, String.class, (c, data) -> {
            seen.add(Map.of("path", data.path()));
            throw new IllegalStateException("private-connection");
        });
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(
                new ToolCall("a", "read", "{\"path\":\"  file  \"}"))), ModelResponse.text("done"));
        var spec = AgentSpec.builder().name("bot").model(model).tools(tool).build();
        try (var runtime = allowed().beforeToolCall(a -> seen.add(a.arguments()))
                .afterToolCall((a, outcome) -> {
                    seen.add(a.arguments());
                    return outcome instanceof ToolResult.Failed ? new ToolResult.Success("cached") : outcome;
                }).build()) {
            var run = runtime.run(spec, request().build());
            assertEquals(List.of(Map.of("path", "file"), Map.of("path", "file"), Map.of("path", "file")), seen);
            assertEquals(new ToolResult.Success("cached"), run.steps().getFirst().toolResults().getFirst().result());
            assertEquals(Message.toolResult("a", "cached"), model.calls().getLast().request().messages().getLast());
            model.assertExhausted();
        }
    }

    @Test
    void aBlockOrRevocationSkipsAllRemainingCallbacksAndExecution() {
        for (String point : List.of("policy", "attempt", "first", "block", "second", "started", "error")) {
            var grant = new AtomicBoolean(true);
            var visited = new ArrayList<String>();
            var events = new ArrayList<RunEvent>();
            var model = ScriptedChatModel.of(ModelResponse.tools(List.of(CALL)), ModelResponse.text("done"));
            var spec = spec(model, (c, input) -> {
                visited.add("handler");
                return "unreachable";
            });
            var request = request().onEvent(event -> {
                events.add(event);
                if (event instanceof RunEvent.ToolStarted && point.equals("started")) {
                    grant.set(false);
                }
            }).build();
            try (var runtime = AgentRuntime.builder().authorization(access -> {
                if (access.discovery()) {
                    return true;
                }
                if (point.equals("error")) {
                    throw new IllegalStateException("private-diagnostic");
                }
                return grant.get() && !(point.equals("policy") && access.arguments().containsValue("private-input"));
            }).onToolAttempt(access -> {
                visited.add("attempt");
                if (point.equals("attempt")) {
                    grant.set(false);
                }
            }).beforeToolCall(access -> {
                visited.add("first");
                if (point.equals("first")) {
                    grant.set(false);
                }
                return !point.equals("block");
            }).beforeToolCall(access -> {
                visited.add("second");
                if (point.equals("second")) {
                    grant.set(false);
                }
                return true;
            }).afterToolCall((access, result) -> {
                visited.add("after");
                return new ToolResult.Success("must not override denial");
            }).build()) {
                var run = runtime.run(spec, request);
                var code = point.equals("error") ? TOOL_AUTH_ERROR : TOOL_DENIED;
                assertEquals(switch (point) {
                    case "policy", "error" -> List.of();
                    case "attempt" -> List.of("attempt");
                    case "first", "block" -> List.of("attempt", "first");
                    default -> List.of("attempt", "first", "second");
                }, visited, point);
                assertEquals(new ToolResult.Denied(code), run.steps().getFirst().toolResults().getFirst().result());
                assertEquals(Message.toolResult("a", code.name()), model.calls().getLast().request().messages().getLast());
                assertEquals(List.of(new RunEvent.ToolDenied(run.runId(), 1, 1, code)),
                        events.stream().filter(RunEvent.ToolDenied.class::isInstance).toList());
                int started = point.equals("started") ? 1 : 0;
                assertEquals(started, events.stream().filter(RunEvent.ToolStarted.class::isInstance).count());
                assertEquals(started, events.stream().filter(RunEvent.ToolFinished.class::isInstance).count());
                model.assertExhausted();
            }
        }
    }

    @Test
    void successCanBecomeAnErrorAndHandlerFailuresCanReceivePublicMessages() {
        for (boolean failing : List.of(false, true)) {
            var seen = new ArrayList<ToolResult.Executed>();
            var calls = new AtomicInteger();
            var outcome = invoke(allowed().afterToolCall((access, result) -> {
                seen.add(result);
                return new ToolResult.Failed("temporarily unavailable");
            }).afterToolCall((access, result) -> {
                seen.add(result);
                return result;
            }), (c, input) -> {
                calls.incrementAndGet();
                if (failing) {
                    throw new IllegalStateException("private-error");
                }
                return "private-value";
            }, failing);
            assertEquals(1, calls.get());
            var failure = new ToolResult.Failed("temporarily unavailable");
            assertEquals(List.of(failing ? new ToolResult.Failed() : new ToolResult.Success("private-value"),
                    failure), seen);
            assertEquals(failure, outcome.result());
            assertEquals(Message.toolResult("a", "temporarily unavailable"), new ToolAction("a", failure).asMessage());
            assertFalse(failure.toString().contains("unavailable"));
            checkEvents(outcome, RunEvent.ToolOutcome.FAILED);
            assertEquals(TraceSpan.Outcome.ERROR, outcome.span().outcome());
            assertFalse(outcome.recorded().contains("private-"));
        }
    }

    @Test
    void onlyBusinessResultsCanBeTransformedEvenWhenTheirTextMatchesAPublicCode() {
        assertEquals(Set.of(ToolResult.Success.class, ToolResult.Failed.class),
                Set.of(ToolResult.Executed.class.getPermittedSubclasses()));
        for (String text : List.of("TOOL_DENIED", "TOOL_NOT_AVAILABLE", "TOOL_TARGET_NOT_ALLOWED",
                "TOOL_TARGET_NOT_FOUND", "TOOL_AUTH_ERROR", "TOOL_FAILED", "TOOL_CANCELLED", "[TOOL_DENIED] x")) {
            var outcome = invoke(allowed().afterToolCall((access, result) ->
                    new ToolResult.Success("business/" + result.content())), (c, input) -> text, false);
            assertEquals(new ToolResult.Success("business/" + text), outcome.result());
            checkEvents(outcome, RunEvent.ToolOutcome.SUCCEEDED);
            assertEquals(TraceSpan.Outcome.OK, outcome.span().outcome());
        }
    }

    @Test
    void throwingOrNullInterceptorsStopWithoutPublishingPartialContent() {
        for (String point : List.of("before", "after", "null")) {
            var visits = new ArrayList<String>();
            var app = allowed().beforeToolCall(access -> {
                visits.add("before");
                if (point.equals("before")) {
                    throw new IllegalStateException("private-guard");
                }
                return true;
            }).afterToolCall((access, result) -> {
                visits.add("after");
                if (point.equals("after")) {
                    throw new AssertionError("private-transform");
                }
                return null;
            }).afterToolCall((access, result) -> {
                visits.add("unexpected");
                return new ToolResult.Success("invalid");
            });
            var outcome = invoke(app, (context, input) -> {
                visits.add("handler");
                return "private-result";
            }, true);
            assertEquals(point.equals("before") ? List.of("before") : List.of("before", "handler", "after"), visits);
            assertEquals(new ToolResult.Failed(), outcome.result());
            assertEquals(TraceSpan.Outcome.ERROR, outcome.span().outcome());
            assertFalse(outcome.recorded().contains("private-"));
            if (point.equals("before")) {
                assertFalse(outcome.events().stream().anyMatch(e -> e instanceof RunEvent.ToolStarted
                        || e instanceof RunEvent.ToolFinished));
            } else {
                checkEvents(outcome, RunEvent.ToolOutcome.FAILED);
            }
        }
    }

    @Test
    void hiddenCallsInvalidTargetsAndMalformedInputNeverEnterEitherChain() {
        var visits = new ArrayList<String>();
        var tool = Tool.define("read", "read", Read.class, String.class, (c, input) -> {
            visits.add("handler");
            return input.path();
        }).targets("path", "private-input", "other");
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(
                new ToolCall("unknown", "hidden", "bad"),
                new ToolCall("target", "read", "{\"path\":\"other\"}"),
                new ToolCall("syntax", "read", "not-json"),
                new ToolCall("schema", "read", "{\"path\":\"private-input\",\"extra\":true}"),
                CALL)), ModelResponse.text("done"));
        var spec = AgentSpec.builder().name("bot").model(model).tools(tool).build();
        try (var runtime = AgentRuntime.builder().authorization(access -> !access.target().orElseThrow().equals("other"))
                .beforeToolCall(access -> visits.add("before/" + access.callId().orElseThrow()))
                .afterToolCall((access, result) -> {
                    visits.add("after/" + access.callId().orElseThrow());
                    return new ToolResult.Success("processed");
                }).build()) {
            var result = runtime.run(spec, request().build());
            assertEquals(List.of("before/a", "handler", "after/a"), visits);
            assertEquals(List.of(new ToolAction("unknown", new ToolResult.Denied(TOOL_NOT_AVAILABLE)),
                    new ToolAction("target", new ToolResult.Denied(TOOL_TARGET_NOT_ALLOWED)),
                    new ToolAction("syntax", new ToolResult.Failed()), new ToolAction("schema", new ToolResult.Failed()),
                    new ToolAction("a", new ToolResult.Success("processed"))), result.steps().getFirst().toolResults());
            model.assertExhausted();
        }
    }

    @Test
    void revocationDuringTransformationDoesNotReleasePartialContentOrInvokeTheNextTransform() {
        for (boolean last : List.of(true, false)) {
            var grant = new AtomicBoolean(true);
            var order = new ArrayList<String>();
            var app = AgentRuntime.builder().authorization(access -> grant.get()).afterToolCall((access, result) -> {
                order.add("mask");
                grant.set(false);
                return new ToolResult.Success("private-partial");
            });
            if (!last) {
                app.afterToolCall((access, result) -> {
                    order.add("unexpected");
                    return new ToolResult.Success("unauthorized");
                });
            }
            var outcome = invoke(app, (c, data) -> {
                order.add("handler");
                return "private-result";
            }, false);
            assertEquals(List.of("handler", "mask"), order);
            assertEquals(new ToolResult.Denied(TOOL_DENIED), outcome.result());
            assertEquals(TraceSpan.Outcome.DENIED, outcome.span().outcome());
            assertEquals(1, outcome.events().stream().filter(RunEvent.ToolDenied.class::isInstance).count());
            assertFalse(outcome.recorded().contains("private-"));
        }
    }

    @Test
    void cancellationSkipsLaterCallbacksAndToolsAndNeverExposesUnfinishedTransformations() {
        for (String point : List.of("before", "handler", "throw", "after")) {
            var signal = new AtomicBoolean();
            var visits = new ArrayList<String>();
            var model = ScriptedChatModel.of(ModelResponse.tools(List.of(CALL,
                    new ToolCall("b", CALL.name(), CALL.arguments()))));
            var spec = spec(model, (c, input) -> {
                visits.add("handler");
                if (point.equals("throw")) {
                    throw new CancellationException("private-diagnostic");
                }
                signal.set(point.equals("handler"));
                return "private-result";
            });
            var store = new InMemoryTraceStore(1);
            var input = request().cancellation(signal::get).allowContentRecording(true).onEvent(event -> {
                if (event instanceof RunEvent.ToolFinished) {
                    signal.set(false);
                }
            }).build();
            try (var runtime = allowed().telemetry(Telemetry.recording(store, (k, f, s) -> s))
                    .beforeToolCall(access -> {
                        signal.set(point.equals("before"));
                        return visits.add("before");
                    }).afterToolCall((access, result) -> {
                        visits.add("after");
                        signal.set(true);
                        return new ToolResult.Success("private-partial");
                    }).afterToolCall((access, result) -> {
                        visits.add("unexpected");
                        return result;
                    }).build()) {
                var run = runtime.run(spec, input);
                assertEquals(RunStatus.CANCELLED, run.status());
                assertEquals(switch (point) {
                    case "before" -> List.of("before");
                    case "after" -> List.of("before", "handler", "after");
                    default -> List.of("before", "handler");
                }, visits);
                assertEquals(List.of(new ToolAction("a", new ToolResult.Cancelled()),
                        new ToolAction("b", new ToolResult.Cancelled())), run.steps().getFirst().toolResults());
                assertEquals(1, model.callCount());
                var trace = store.find(SessionKey.of(spec, input), run.runId()).orElseThrow();
                assertFalse(TraceCodec.encode(trace).contains("private-"));
            }
        }
    }

    @Test
    void cancelledInterceptorDependencyIsLocalUnlessTheRunWasCancelledToo() {
        for (String phase : List.of("attempt", "before", "after")) {
            for (boolean cancelRun : List.of(false, true)) {
                var signal = new AtomicBoolean();
                var cancelled = new java.util.concurrent.CompletableFuture<String>();
                cancelled.cancel(false);
                var calls = new ArrayList<String>();
                var delivered = new ArrayList<String>();
                var second = new ToolCall("b", "read", "{\"path\":\"second\"}");
                var model = ScriptedChatModel.of(ModelResponse.tools(List.of(CALL, second)), ModelResponse.text("done"));
                var spec = spec(model, (c, input) -> {
                    calls.add(input.path());
                    return "ok";
                });
                var request = request().cancellation(signal::get).build();
                try (var app = allowed().onToolAttempt(a -> {
                    if (phase.equals("attempt") && a.callId().orElseThrow().equals("a")) {
                        signal.set(cancelRun);
                        cancelled.join();
                    }
                }).beforeToolCall(a -> {
                    if (phase.equals("before") && a.callId().orElseThrow().equals("a")) {
                        signal.set(cancelRun);
                        cancelled.join();
                    }
                    return true;
                }).afterToolCall((a, result) -> {
                    if (phase.equals("after") && a.callId().orElseThrow().equals("a")) {
                        signal.set(cancelRun);
                        cancelled.join();
                    }
                    return result;
                }).afterToolCall((a, result) -> {
                    delivered.add(a.callId().orElseThrow());
                    return result;
                }).build()) {
                    var run = app.run(spec, request);
                    var actions = run.steps().getFirst().toolResults();
                    assertEquals(cancelRun ? List.of() : List.of("b"), delivered);
                    if (cancelRun) {
                        assertEquals(RunStatus.CANCELLED, run.status());
                        assertEquals(List.of(new ToolAction("a", new ToolResult.Cancelled()),
                                new ToolAction("b", new ToolResult.Cancelled())), actions);
                        assertEquals(1, model.callCount());
                        assertEquals(!phase.equals("after") ? List.of() : List.of("private-input"), calls);
                    } else {
                        assertEquals(RunStatus.COMPLETED, run.status());
                        assertEquals(List.of(new ToolAction("a", new ToolResult.Failed()),
                                new ToolAction("b", new ToolResult.Success("ok"))), actions);
                        assertEquals(List.of(Message.toolResult("a", "TOOL_FAILED"), Message.toolResult("b", "ok")),
                                model.calls().getLast().request().messages().stream()
                                        .filter(m -> m.role() == Message.Role.TOOL).toList());
                        assertEquals(!phase.equals("after") ? List.of("second") : List.of("private-input", "second"), calls);
                        model.assertExhausted();
                    }
                }
            }
        }
    }

    @Test
    @Timeout(10)
    void sharedInterceptorsPreserveTheCurrentUsersResourcesAndResult() {
        var barrier = new CountDownLatch(2);
        var resource = ResourceKey.of("prefix", String.class);
        var model = new AbstractChatModel(new ModelConfig("fixture", ModelCapabilities.unknown(
                ModelCapabilities.Feature.TOOLS))) {
            @Override
            protected ModelResponse doGenerate(ModelRequest request) {
                var message = request.messages().getLast();
                return message.role() == Message.Role.TOOL ? ModelResponse.text(message.text())
                        : ModelResponse.tools(List.of(CALL));
            }
        };
        var tool = Tool.define("read", "read", Read.class, String.class, (c, data) -> {
            barrier.countDown();
            if (!barrier.await(3, TimeUnit.SECONDS)) {
                throw new IllegalStateException();
            }
            return c.identity().userId();
        });
        var spec = AgentSpec.builder().name("bot").model(model).tools(tool).build();
        try (var app = allowed().beforeToolCall(a -> a.context().get(resource).isPresent())
                .afterToolCall((a, value) -> new ToolResult.Success(a.context().require(resource) + value.content()))
                .build()) {
            var alice = app.start(spec, request().resource(resource, "A/").build(), ignored -> {});
            var bob = app.start(spec, request().identity(new RunIdentity("org", "bob")).resource(resource, "B/").build(),
                    ignored -> {});
            assertEquals("A/alice", alice.await().output());
            assertEquals("B/bob", bob.await().output());
        }
    }

    @Test
    void guardsAndTransformationsAreFrozenAtBuildTime() {
        var builder = allowed().beforeToolCall(a -> true).afterToolCall((a, value) -> value);
        assertThrows(NullPointerException.class, () -> builder.beforeToolCall(null));
        assertThrows(NullPointerException.class, () -> builder.afterToolCall(null));
        assertThrows(NullPointerException.class, () -> new ToolResult.Failed(null));
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(CALL)), ModelResponse.text("done"));
        try (var runtime = builder.build()) {
            builder.beforeToolCall(a -> false).afterToolCall((a, result) -> new ToolResult.Failed());
            var result = runtime.run(spec(model, (c, input) -> "ok"), request().build());
            assertEquals(new ToolResult.Success("ok"), result.steps().getFirst().toolResults().getFirst().result());
        }
    }
}
