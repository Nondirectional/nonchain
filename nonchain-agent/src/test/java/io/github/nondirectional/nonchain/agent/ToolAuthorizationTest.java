package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.model.ToolSchema;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.TreeMap;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static org.junit.jupiter.api.Assertions.*;

class ToolAuthorizationTest {
    private record Read(String path) {}
    private record Empty() {}

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(new RunIdentity("org", "user-A")).sessionId("session").input("go");
    }

    private static List<?> targets(ToolSchema schema, String field) {
        var props = (Map<?, ?>) schema.parameters().definition().get("properties");
        return (List<?>) ((Map<?, ?>) props.get(field)).get("enum");
    }

    @Test
    void onlyARequiredStringCanBeRestrictedAndAnnotatedDefinitionsMatch() {
        record Options(String path, int count, Optional<String> note) {}
        class Service {
            @ToolDef(name = "read", description = "read", targetField = "path", targets = {"a", "b"})
            public String read(Options options) {
                return options.path();
            }
        }
        var open = Tool.define("read", "read", Options.class, String.class, (context, options) -> options.path());
        var source = new String[]{"a", "b"};
        var typed = open.targets("path", source);
        source[1] = "changed";
        assertEquals(List.of("a", "b"), targets(typed.schema(), "path"));
        assertEquals(typed.schema(), ToolCatalog.scan(new Service()).schemas().getFirst());
        assertNull(targets(open.schema(), "path"));
        for (var field : List.of("missing", "count", "note")) {
            assertThrows(IllegalArgumentException.class, () -> open.targets(field, "a"));
        }
        assertThrows(IllegalArgumentException.class, () -> open.targets("path"));
        assertThrows(IllegalArgumentException.class, () -> open.targets("path", " "));
        assertThrows(IllegalArgumentException.class, () -> open.targets("path", "a", "a"));
        assertThrows(IllegalStateException.class, () -> typed.targets("path", "c"));
    }

    @Test
    void snapshotsAreDetachedAndContainerChecksArePerCandidate() {
        var read = Tool.define("read", "read", Read.class, String.class, (c, i) -> i.path()).targets("path", "a", "b");
        var spec = AgentSpec.builder().name("bot").model(ScriptedChatModel.of()).tools(read).build();
        var request = request().build();
        var run = new Run(spec, request, Session.empty(SessionKey.of(spec, request)));
        var grant = new AtomicBoolean(true);
        var inspected = new ArrayList<ToolAccess>();
        ToolAuthorization policy = access -> {
            inspected.add(access);
            return grant.get() && access.target().orElseThrow().equals("b");
        };
        var first = ToolDiscovery.collect(run, policy);
        grant.set(false);
        var next = ToolDiscovery.collect(run, policy);
        assertEquals(List.of("b"), first.entries().get("read").targets());
        assertEquals(List.of("b"), targets(first.schemas().getFirst(), "path"));
        assertEquals(List.of("a", "b"), targets(read.schema(), "path"));
        assertTrue(next.entries().isEmpty());
        assertTrue(next.schemas().isEmpty());
        assertEquals(List.of("a", "b", "a", "b"), inspected.stream().map(a -> a.target().orElseThrow()).toList());
        assertTrue(inspected.stream().allMatch(a -> a.discovery() && a.callId().isEmpty() && a.arguments().isEmpty()
                && a.context().identity().equals(request.identity()) && a.toolName().equals("read")));
        assertThrows(UnsupportedOperationException.class, first.entries()::clear);
        assertThrows(UnsupportedOperationException.class, first.entries().get("read").targets()::clear);
        assertThrows(UnsupportedOperationException.class, targets(first.schemas().getFirst(), "path")::clear);
    }

    private static ModelResponse call(String name, String arguments) {
        return ModelResponse.tools(List.of(new ToolCall("id", name, arguments)));
    }

    private static AgentSpec spec(ScriptedChatModel model, Tool<?, ?>... tools) {
        return AgentSpec.builder().name("bot").model(model).tools(tools).build();
    }

    private static ToolResult action(RunResult result) {
        return result.steps().getFirst().toolResults().getFirst().result();
    }

    @Test
    void theDiscoveryGrantIsRequiredEvenIfExecutionWouldBeAllowed() {
        var calls = new AtomicInteger();
        var allowed = Tool.define("visible", "ok", Empty.class, String.class, (c, i) -> "visible");
        var hidden = Tool.define("hidden", "no", Empty.class, Integer.class, (c, i) -> calls.incrementAndGet());
        for (boolean throwsAtDiscovery : List.of(false, true)) {
            var model = ScriptedChatModel.of(call("hidden", "not even JSON"), ModelResponse.text("done"));
            var events = new ArrayList<RunEvent>();
            var attempts = new ArrayList<ToolAccess>();
            try (var runtime = AgentRuntime.builder().authorization(access -> {
                if (!access.discovery() || access.toolName().equals("visible")) {
                    return true;
                }
                if (throwsAtDiscovery) {
                    throw new IllegalArgumentException("private");
                }
                return false;
            }).onToolAttempt(attempts::add).build()) {
                var result = runtime.run(spec(model, allowed, hidden), request().onEvent(events::add).build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(new ToolResult.Denied(TOOL_NOT_AVAILABLE), action(result));
                assertTrue(attempts.isEmpty());
                assertEquals(0, calls.get());
                assertTrue(events.contains(new RunEvent.ToolDenied(result.runId(), 1, 1, TOOL_NOT_AVAILABLE)));
                assertTrue(model.calls().stream().allMatch(c -> c.request().tools().equals(List.of(allowed.schema()))));
                assertEquals(Message.toolResult("id", "TOOL_NOT_AVAILABLE"),
                        model.calls().getLast().request().messages().getLast());
                model.assertExhausted();
            }
        }
    }

    @Test
    void executionPolicySeesImmutableBusinessArgumentsBeforeAnyHandler() {
        var policyInputs = new ArrayList<ToolAccess>();
        var attempts = new ArrayList<ToolAccess>();
        var calls = new AtomicInteger();
        var tool = Tool.define("read", "read", Read.class, Integer.class, (c, i) -> calls.incrementAndGet());
        var model = ScriptedChatModel.of(call("read", "{\"path\":\"/secret\"}"), ModelResponse.text("done"));
        try (var runtime = AgentRuntime.builder().authorization(a -> {
            if (a.discovery()) {
                return true;
            }
            policyInputs.add(a);
            return !a.arguments().get("path").equals("/secret");
        }).onToolAttempt(attempts::add).build()) {
            var result = runtime.run(spec(model, tool), request().build());
            assertEquals(new ToolResult.Denied(TOOL_DENIED), action(result));
            assertEquals(Message.toolResult("id", "TOOL_DENIED"), model.calls().getLast().request().messages().getLast());
            assertEquals(0, calls.get());
            assertTrue(attempts.isEmpty());
            var inspected = policyInputs.getFirst();
            assertEquals(Map.of("path", "/secret"), inspected.arguments());
            assertThrows(UnsupportedOperationException.class, inspected.arguments()::clear);
            assertEquals(Optional.of("id"), inspected.callId());
            assertTrue(inspected.target().isEmpty());
        }
    }

    @Test
    void forgedIdentifiersDoNotOverrideRealHostOrBreakAuthorizedNoArgCalls() {
        var key = ResourceKey.of("database", String.class);
        for (boolean streaming : List.of(true, false)) {
            var calls = new ArrayList<ToolContext>();
            var accesses = new ArrayList<ToolAccess>();
            class Service {
                @ToolDef(name = "fetch", description = "test")
                public String fetch(ToolContext c, Empty empty) {
                    calls.add(c);
                    return c.require(key).equals("resource") ? "ok" : "wrong resource";
                }
            }
            var model = ScriptedChatModel.of(call("fetch", """
                    {"tenantId":"fake","userId":"fake","sessionId":"fake","agentId":"fake"}
                    """), ModelResponse.text("done"));
            var spec = AgentSpec.builder().name("bot").tools(ToolCatalog.scan(new Service())).model(model).build();
            var events = new ArrayList<RunEvent>();
            var request = request().resource(key, "resource").onEvent(events::add);
            if (streaming) {
                request.onText(ignored -> {});
            }
            try (var runtime = AgentRuntime.builder().authorization(a -> {
                accesses.add(a);
                return true;
            }).build()) {
                var input = request.build();
                var result = runtime.run(spec, input);
                assertEquals(1, calls.size());
                assertEquals(SessionKey.of(spec, input), calls.getFirst().session());
                assertEquals("user-A", calls.getFirst().identity().userId());
                assertEquals(result.runId(), calls.getFirst().runId());
                assertEquals(new ToolResult.Success("ok"), action(result));
                assertTrue(model.calls().stream().allMatch(c -> streaming == c.streaming()));
                assertEquals(Message.toolResult("id", "ok"), model.calls().getLast().request().messages().getLast());
                assertFalse(events.stream().anyMatch(RunEvent.ToolDenied.class::isInstance));
                assertTrue(accesses.stream().anyMatch(a -> !a.discovery()));
                assertTrue(accesses.stream().allMatch(a -> a.arguments().isEmpty()
                        && a.context().identity() == input.identity()));
            }
        }
    }

    @Test
    void aBusinessFieldCalledUserIdCannotChangeTheAuthenticatedIdentity() {
        record Lookup(String userId) {}
        var tool = Tool.define("lookup", "lookup", Lookup.class, String.class,
                (c, i) -> c.identity().userId() + "/" + i.userId());
        var model = ScriptedChatModel.of(call("lookup", "{\"userId\":\"user-B\"}"), ModelResponse.text("done"));
        try (var runtime = AgentRuntime.builder().authorization(a -> a.discovery()
                || "user-A".equals(a.context().identity().userId()) && "user-B".equals(a.arguments().get("userId")))
                .build()) {
            assertEquals(new ToolResult.Success("user-A/user-B"),
                    action(runtime.run(spec(model, tool), request().build())));
        }
    }

    @Test
    void noPublicCatalogOrRuntimeBypassAndSnapshotsCannotCrossRuns() {
        var calls = new AtomicInteger();
        var read = Tool.define("read", "read", Empty.class, Integer.class, (c, i) -> calls.incrementAndGet());
        var model = ScriptedChatModel.of(call("read", "{}"), ModelResponse.text("ok"));
        var spec = spec(model, read);
        var request = request().build();
        var policy = (ToolAuthorization) access -> access.discovery();
        try (var runtime = AgentRuntime.builder().authorization(policy).build()) {
            var result = runtime.run(spec, request);
            assertEquals(new ToolResult.Denied(TOOL_DENIED), action(result));
            assertEquals(List.of(read.schema()), model.calls().getFirst().request().tools());
        }
        var session = Session.empty(SessionKey.of(spec, request));
        var origin = new Run(spec, request, session);
        var other = new Run(spec, request, session);
        var executor = new ToolExecutor(a -> true, a -> {}, List.of(), List.of(), 1);
        var snapshot = executor.discover(origin);
        var value = snapshot.executeOne(other, 1, 1, 1, new ToolCall("id", "read", "{}"));
        assertEquals(new ToolResult.Denied(TOOL_NOT_AVAILABLE), value.result());
        for (var api : List.of(Tool.class, ToolCatalog.class, AgentSpec.class, AgentRuntime.class)) {
            assertFalse(Arrays.stream(api.getMethods()).anyMatch(m -> m.getName().equals("invoke")
                    || m.getReturnType() == Tool.Handler.class));
        }
        assertEquals(0, calls.get());
    }

    @Test
    void newGrantsWaitForTheNextSnapshotAndOldGrantsCannotSurviveRevocation() {
        var allowed = new java.util.concurrent.atomic.AtomicReference<>("a");
        var calls = new ArrayList<String>();
        var read = Tool.define("read", "read", Read.class, String.class, (c, i) -> {
            calls.add(i.path());
            return "value";
        }).targets("path", "a", "b");
        var model = ScriptedChatModel.builder().respond(call -> {
            allowed.set("b");
            return ModelResponse.tools(List.of(new ToolCall("a", "read", "{\"path\":\"a\"}"),
                    new ToolCall("b", "read", "{\"path\":\"b\"}"),
                    new ToolCall("c", "read", "{\"path\":\"unknown\"}"),
                    new ToolCall("missing", "read", "{}"),
                    new ToolCall("invalid", "read", "{\"path\":1}")));
        }).reply(call("read", "{\"path\":\"b\"}")).reply(ModelResponse.text("done")).build();
        try (var runtime = AgentRuntime.builder().authorization(a -> a.target().orElseThrow().equals(allowed.get()))
                .build()) {
            var result = runtime.run(spec(model, read), request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of("b"), calls);
            assertEquals(List.of("a"), targets(model.calls().getFirst().request().tools().getFirst(), "path"));
            assertEquals(List.of("b"), targets(model.calls().get(1).request().tools().getFirst(), "path"));
            assertEquals(List.of(
                    new ToolAction("a", new ToolResult.Denied(TOOL_DENIED)),
                    new ToolAction("b", new ToolResult.Denied(TOOL_TARGET_NOT_ALLOWED)),
                    new ToolAction("c", new ToolResult.Denied(TOOL_TARGET_NOT_ALLOWED)),
                    new ToolAction("missing", new ToolResult.Denied(TOOL_TARGET_NOT_ALLOWED)),
                    new ToolAction("invalid", new ToolResult.Denied(TOOL_TARGET_NOT_ALLOWED))),
                    result.steps().getFirst().toolResults());
            assertEquals(List.of(new ToolAction("id", new ToolResult.Success("value"))),
                    result.steps().get(1).toolResults());
            model.assertExhausted();
        }
    }

    @Test
    void decimalNormalizationDoesNotImposeAnotherJsonInputLimit() {
        record Quote(BigDecimal amount) {}
        for (int digits : List.of(996, 997)) {
            var literal = "1".repeat(digits) + "e10";
            var amount = new BigDecimal(literal);
            var calls = new ArrayList<BigDecimal>();
            var attempts = new ArrayList<ToolAccess>();
            var quote = Tool.define("quote", "quote", Quote.class, String.class, (c, input) -> {
                calls.add(input.amount());
                return "quoted";
            });
            var model = ScriptedChatModel.of(call("quote", "{\"amount\":" + literal + "}"),
                    ModelResponse.text("done"));
            try (var runtime = AgentRuntime.builder().authorization(access -> access.discovery()
                    || amount.equals(access.arguments().get("amount"))).onToolAttempt(attempts::add).build()) {
                var result = runtime.run(spec(model, quote), request().build());
                assertEquals(new ToolResult.Success("quoted"), action(result));
                assertEquals(List.of(amount), calls);
                assertEquals(List.of(Map.of("amount", amount)), attempts.stream().map(ToolAccess::arguments).toList());
                model.assertExhausted();
            }
        }
    }

    @Test
    void normalizationCannotRedirectAnAuthorizedOperation() {
        record Redirect(String path) {
            Redirect {
                path = "other";
            }
        }
        var calls = new AtomicInteger();
        var read = Tool.define("read", "read", Redirect.class, Integer.class, (c, i) -> calls.incrementAndGet());
        for (boolean targeted : List.of(false, true)) {
            var model = ScriptedChatModel.of(call("read", "{\"path\":\"allowed\"}"), ModelResponse.text("done"));
            try (var runtime = AgentRuntime.builder().authorization(a -> a.discovery()
                    || a.arguments().get("path").equals("allowed")).build()) {
                var result = runtime.run(spec(model, targeted ? read.targets("path", "allowed", "other") : read),
                        request().build());
                assertEquals(new ToolResult.Denied(targeted ? TOOL_TARGET_NOT_ALLOWED : TOOL_DENIED), action(result));
                assertEquals(0, calls.get());
            }
        }
    }

    @Test
    void revocationDuringPreparationHasNoExecutionEventsAndMarksTheToolSpan() {
        var allowed = new AtomicBoolean(true);
        var calls = new AtomicInteger();
        var attempts = new AtomicInteger();
        var tool = Tool.define("read", "read", Empty.class, Integer.class, (c, i) -> calls.incrementAndGet());
        var model = ScriptedChatModel.of(call("read", "{}"), ModelResponse.text("done"));
        var events = new ArrayList<RunEvent>();
        var store = new InMemoryTraceStore(1);
        var spec = spec(model, tool);
        var request = request().onEvent(events::add).build();
        try (var runtime = AgentRuntime.builder().telemetry(Telemetry.metadata(store)).authorization(a -> allowed.get())
                .onToolAttempt(a -> {
                    attempts.incrementAndGet();
                    allowed.set(false);
                }).build()) {
            var result = runtime.run(spec, request);
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(new ToolResult.Denied(TOOL_DENIED), action(result));
            assertEquals(1, attempts.get());
            assertEquals(0, calls.get());
            assertTrue(model.calls().getLast().request().tools().isEmpty());
            assertFalse(events.stream().anyMatch(e -> e instanceof RunEvent.ToolStarted
                    || e instanceof RunEvent.ToolFinished));
            assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 1, 1, TOOL_DENIED)),
                    events.stream().filter(RunEvent.ToolDenied.class::isInstance).toList());
            var trace = store.find(SessionKey.of(spec, request), result.runId()).orElseThrow();
            assertEquals(List.of(TraceSpan.Outcome.DENIED), trace.spans().stream()
                    .filter(s -> s.kind() == TraceSpan.Kind.TOOL).map(TraceSpan::outcome).toList());
        }
    }

    @Test
    void revocationOrCancellationAtToolStartedStillPreventsTheEffect() {
        for (boolean cancel : List.of(false, true)) {
            var allowed = new AtomicBoolean(true);
            var cancelled = new AtomicBoolean();
            var calls = new AtomicInteger();
            var tool = Tool.define("read", "read", Empty.class, Integer.class, (c, i) -> calls.incrementAndGet());
            var model = ScriptedChatModel.of(call("read", "{}"), ModelResponse.text("done"));
            var events = new ArrayList<RunEvent>();
            var input = request().cancellation(cancelled::get).onEvent(e -> {
                events.add(e);
                if (e instanceof RunEvent.ToolStarted) {
                    allowed.set(false);
                    cancelled.set(cancel);
                }
            }).build();
            try (var runtime = AgentRuntime.builder().authorization(a -> allowed.get()).build()) {
                var result = runtime.run(spec(model, tool), input);
                assertEquals(0, calls.get());
                assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.COMPLETED, result.status());
                assertEquals(cancel ? new ToolResult.Cancelled() : new ToolResult.Denied(TOOL_DENIED), action(result));
                assertEquals(1, events.stream().filter(RunEvent.ToolStarted.class::isInstance).count());
                assertEquals(List.of(new RunEvent.ToolFinished(result.runId(), 1, 1,
                                cancel ? RunEvent.ToolOutcome.CANCELLED : RunEvent.ToolOutcome.DENIED)),
                        events.stream().filter(RunEvent.ToolFinished.class::isInstance).toList());
            }
        }
    }

    @Test
    @Timeout(10)
    void twoConcurrentUsersShareDefinitionsButNeverGrantsOrHandles() {
        record Answer(String label) {}
        var handle = ResourceKey.of("client", String.class);
        var entered = new CountDownLatch(2);
        var tool = Tool.define("read", "read", Read.class, Answer.class, (c, i) -> {
            entered.countDown();
            if (!entered.await(4, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Did not run concurrently");
            }
            return new Answer(i.path() + "/" + c.require(handle));
        }).targets("path", "a", "b");
        var model = new AbstractChatModel(new ModelConfig("test", ModelCapabilities.unknown(
                ModelCapabilities.Feature.TOOLS))) {
            @Override
            protected ModelResponse doGenerate(ModelRequest request) {
                var last = request.messages().getLast();
                if (last.role() == Message.Role.TOOL) {
                    return ModelResponse.text(last.text());
                }
                var visible = targets(request.tools().getFirst(), "path");
                assertEquals(List.of(last.text()), visible);
                return call("read", "{\"path\":\"" + visible.getFirst() + "\"}");
            }
        };
        var spec = AgentSpec.builder().name("test").tools(tool).model(model).build();
        try (var runtime = AgentRuntime.builder().authorization(a -> a.context().identity().userId()
                .equals(a.target().orElseThrow())).build()) {
            var a = runtime.start(spec, request().identity(new RunIdentity("org", "a")).input("a")
                    .resource(handle, "one").build(), ignored -> {});
            var b = runtime.start(spec, request().identity(new RunIdentity("org", "b")).input("b")
                    .resource(handle, "two").build(), ignored -> {});
            assertEquals("{\"label\":\"a/one\"}", a.await().output());
            assertEquals("{\"label\":\"b/two\"}", b.await().output());
        }
    }

    @Test
    void equalMapsWithDifferentIterationOrderStillRequireAuthorizationOfTheActualRoute() {
        record Routes(Map<String, String> routes) {
            Routes {
                routes = Collections.unmodifiableMap(new TreeMap<>(routes));
            }
        }
        var calls = new AtomicInteger();
        var attempts = new AtomicInteger();
        var events = new ArrayList<RunEvent>();
        var inspected = new ArrayList<Object>();
        var tool = Tool.define("route", "route", Routes.class, String.class, (c, i) -> {
            calls.incrementAndGet();
            return i.routes().keySet().iterator().next();
        });
        var model = ScriptedChatModel.of(call("route", """
                {"routes":{"safe":"1","admin":"2"}}
                """), ModelResponse.text("done"));
        try (var runtime = AgentRuntime.builder().authorization(a -> {
            if (a.discovery()) {
                return true;
            }
            var routes = (Map<?, ?>) a.arguments().get("routes");
            Object first = routes.keySet().iterator().next();
            inspected.add(first);
            return "safe".equals(first);
        }).onToolAttempt(a -> attempts.incrementAndGet()).build()) {
            var result = runtime.run(spec(model, tool), request().onEvent(events::add).build());
            assertEquals(new ToolResult.Denied(TOOL_DENIED), action(result));
            assertEquals("admin", inspected.getLast());
            assertEquals(0, attempts.get());
            assertEquals(0, calls.get());
            assertFalse(events.stream().anyMatch(e -> e instanceof RunEvent.ToolStarted
                    || e instanceof RunEvent.ToolFinished));
            model.assertExhausted();
        }
    }

    @Test
    @Timeout(10)
    void aSubscriberStillReplayingHistoryIsNotAnExecutionGate() throws Exception {
        var send = new java.util.concurrent.CompletableFuture<ModelResponse>();
        var started = new CountDownLatch(1);
        var replay = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var attempts = new AtomicInteger();
        var observed = new AtomicInteger();
        var model = ScriptedChatModel.builder().respond(c -> {
            started.countDown();
            return send.join();
        }).reply(ModelResponse.text("done")).build();
        var tool = Tool.define("read", "read", Empty.class, String.class, (c, i) -> "ok");
        try (var runtime = AgentRuntime.builder().authorization(a -> true)
                .onToolAttempt(a -> attempts.incrementAndGet()).build();
             var pool = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor()) {
            var handle = runtime.start(spec(model, tool), request().build(), ignored -> {});
            try {
                assertTrue(started.await(3, TimeUnit.SECONDS));
                var subscription = pool.submit(() -> handle.subscribe(event -> {
                    if (event instanceof RunEvent.Started) {
                        replay.countDown();
                        try {
                            release.await();
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                        }
                    } else if (event instanceof RunEvent.ToolStarted) {
                        observed.incrementAndGet();
                    }
                }));
                assertTrue(replay.await(3, TimeUnit.SECONDS));
                send.complete(call("read", "{}"));
                var completed = pool.submit(handle::await).get(3, TimeUnit.SECONDS);
                assertEquals(new ToolResult.Success("ok"), action(completed));
                assertEquals(1, attempts.get());
                assertEquals(0, observed.get());
                release.countDown();
                subscription.get(3, TimeUnit.SECONDS).close();
                assertEquals(1, observed.get());
            } finally {
                release.countDown();
                send.complete(ModelResponse.text("stop"));
            }
        }
    }
}
