package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class SessionScopeTest {
    private static final RunIdentity ALICE = new RunIdentity("private-tenant", "private-alice");
    private static final SessionKey HOME = new SessionKey(ALICE, "bot", "home");
    private static final SessionKey BOB = new SessionKey(new RunIdentity("private-tenant", "bob"), "bot", "home");

    private static RunRequest.Builder request(SessionKey key) {
        return RunRequest.builder().identity(key.identity()).sessionId(key.sessionId()).input("now");
    }

    private static AgentSpec agent(ScriptedChatModel model) {
        return AgentSpec.builder().name("bot").model(model).build();
    }

    private static SessionStore store(Function<SessionKey, Session> load, SessionStore writer) {
        return new SessionStore() {
            @Override
            public Session load(SessionKey key) {
                return load.apply(key);
            }

            @Override
            public long append(SessionKey key, long expectedVersion, List<Message> entries) {
                if (writer == null) {
                    throw new AssertionError("Unexpected write");
                }
                return writer.append(key, expectedVersion, entries);
            }
        };
    }

    @Test
    void defaultRuntimeHasNoSharedHistoryAndAllScopeComponentsAreRequired() {
        var model = ScriptedChatModel.of(ModelResponse.text("one"), ModelResponse.text("two"));
        var spec = agent(model);
        try (var runtime = AgentRuntime.builder().build()) {
            for (var current : List.of("first", "second")) {
                var input = request(HOME).input(current).build();
                assertEquals(RunStatus.COMPLETED, runtime.run(spec, input).status());
                assertEquals(List.of(Message.user(current)), model.calls().getLast().request().messages());
            }
        }
        assertThrows(NullPointerException.class, () -> AgentRuntime.builder().sessionStore(null));
        for (String missing : new String[]{null, "", " "}) {
            assertThrows(IllegalArgumentException.class, () -> new RunIdentity(missing, "alice"));
            assertThrows(IllegalArgumentException.class, () -> new RunIdentity("tenant", missing));
            assertThrows(IllegalArgumentException.class, () -> new SessionKey(ALICE, missing, "home"));
            assertThrows(IllegalArgumentException.class, () -> request(HOME).sessionId(missing).build());
        }
    }

    @Test
    void configuredHistoryPrecedesTheMessageInputInBlockingAndStreamingRunsAndClearIsScoped() {
        var store = new InMemorySessionStore();
        var other = new SessionKey(ALICE, "bot", "different");
        store.append(HOME, 0, List.of(Message.user("a")));
        store.append(HOME, 1, List.of(Message.assistant("b"), Message.user("c"), Message.assistant("d")));
        store.append(other, 0, List.of(Message.user("different")));
        var snapshot = store.load(HOME).transcript().entries();
        assertThrows(UnsupportedOperationException.class, snapshot::clear);
        var copy = new ArrayList<>(snapshot);
        copy.clear();
        assertEquals(4, store.load(HOME).transcript().entries().size());
        var model = ScriptedChatModel.of(ModelResponse.text("first"), ModelResponse.text("second"),
                ModelResponse.text("third"));
        var spec = AgentSpec.builder().name("bot").instructions("trusted").model(model).build();
        var text = new StringBuilder();
        try (var runtime = AgentRuntime.builder().sessionStore(store).build()) {
            var input = request(HOME).input(Message.user("now")).onText(text::append).build();
            assertEquals(RunStatus.COMPLETED, runtime.run(spec, input).status());
            assertEquals("first", text.toString());
            assertEquals(List.of(Message.system("trusted"), Message.user("a"), Message.assistant("b"),
                    Message.user("c"), Message.assistant("d"), input.input()),
                    model.calls().getFirst().request().messages());
            store.clear(HOME, store.load(HOME).version());
            assertEquals(RunStatus.COMPLETED, runtime.run(spec, request(HOME).build()).status());
            assertEquals(List.of(Message.system("trusted"), input.input()),
                    model.calls().getLast().request().messages());
            assertEquals(RunStatus.COMPLETED, runtime.run(spec, request(other).build()).status());
            assertEquals(List.of(Message.system("trusted"), Message.user("different"), input.input()),
                    model.calls().getLast().request().messages());
            assertEquals(4, snapshot.size());
        }
        assertDoesNotThrow(() -> store.load(other));
    }

    @Test
    void aMultiStepRunLoadsOnceAndDoesNotExecuteHistoricalTools() {
        var memory = new InMemorySessionStore();
        var past = new ToolCall("old", "old_lookup", "{}");
        var history = List.of(Message.user("then"), Message.assistant("", List.of(past)),
                Message.toolResult("old", "known"), Message.assistant("done"));
        memory.append(HOME, 0, history);
        var reads = new AtomicInteger();
        var store = store(key -> {
            reads.incrementAndGet();
            return memory.load(key);
        }, memory);
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("live", "unknown", "{}"))),
                ModelResponse.text("ok"));
        try (var runtime = AgentRuntime.builder().sessionStore(store).build()) {
            var result = runtime.run(agent(model), request(HOME).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(1, reads.get());
            assertEquals(2, result.steps().size());
            assertEquals(1, result.steps().getFirst().toolResults().size());
            for (var call : model.calls()) {
                var messages = call.request().messages();
                assertEquals(history, messages.subList(0, 4));
                assertEquals(Message.user("now"), messages.get(4));
                assertEquals(call.number() == 1 ? 5 : 7, messages.size());
            }
        }
    }

    @Test
    void wrongOwnerNullAndFaultsFailClosedWithOneTerminalAndAnOwnerScopedTrace() {
        var failure = new IllegalStateException("private-fault");
        var cancelledDependency = new CancellationException("private-cancel");
        var mismatches = List.of(BOB, new SessionKey(new RunIdentity("other", "private-alice"), "bot", "home"),
                new SessionKey(ALICE, "other", "home"), new SessionKey(ALICE, "bot", "other"));
        for (var key : mismatches) {
            checkFault(ignored -> new Session(key, 1, new Transcript(List.of(Message.user("private-leak")))),
                    false, null);
        }
        checkFault(ignored -> null, false, null);
        checkFault(ignored -> { throw failure; }, false, failure);
        checkFault(ignored -> { throw cancelledDependency; }, false, cancelledDependency);
        checkFault(ignored -> { throw failure; }, true, null);
    }

    private static void checkFault(Function<SessionKey, Session> load, boolean confidential, RuntimeException expected) {
        var diagnostics = new ArrayList<RuntimeException>();
        var events = new ArrayList<RunEvent>();
        var traces = new InMemoryTraceStore(1);
        var model = ScriptedChatModel.of();
        var telemetry = Telemetry.recording(traces, (owner, field, value) -> value);
        try (var runtime = AgentRuntime.builder().sessionStore(store(load, null)).telemetry(telemetry)
                .diagnostics((id, cause) -> diagnostics.add(cause)).build()) {
            var input = request(HOME).privateContext(confidential).allowContentRecording(true).build();
            var handle = runtime.start(agent(model), input, events::add);
            var result = handle.await();
            assertEquals(RunStatus.FAILED, handle.status());
            assertEquals(RunFailure.SESSION_LOAD_ERROR, result.failure().orElseThrow());
            assertEquals("", result.output());
            assertTrue(result.steps().isEmpty());
            assertEquals(0, model.callCount());
            assertEquals(List.of(new RunEvent.Started(handle.runId()),
                    new RunEvent.Terminal(handle.runId(), RunStatus.FAILED, 0)), events);
            var trace = traces.find(HOME, handle.runId()).orElseThrow();
            assertTrue(traces.find(BOB, handle.runId()).isEmpty());
            assertEquals(result.failure(), trace.failure());
            var json = TraceCodec.encode(trace);
            assertEquals(trace, TraceCodec.decode(json));
            assertFalse((json + events + result).contains("private-"));
            assertEquals(confidential ? 0 : 1, diagnostics.size());
            if (expected != null) {
                assertSame(expected, diagnostics.getFirst());
            }
        }
    }

    @Test
    void rejectedRequestsQueuedCancellationAndZeroBudgetNeverReadStorage() {
        var reads = new AtomicInteger();
        var queued = new AtomicReference<Runnable>();
        var model = ScriptedChatModel.of();
        var spec = agent(model);
        var input = request(HOME).build();
        var store = store(key -> {
            reads.incrementAndGet();
            return Session.empty(key);
        }, null);
        try (var runtime = AgentRuntime.builder().sessionStore(store).executor(queued::set)
                .maxConcurrentAsyncRuns(1).build()) {
            var handle = runtime.start(spec, input, ignored -> {});
            assertThrows(RejectedExecutionException.class, () -> runtime.start(spec, input, ignored -> {}));
            assertTrue(handle.cancel());
            queued.get().run();
            assertEquals(RunStatus.CANCELLED, handle.await().status());
            assertEquals(RunStatus.BUDGET_EXCEEDED,
                    runtime.run(spec, request(HOME).modelCallBudget(0).build()).status());
            assertEquals(RunStatus.CANCELLED, runtime.run(spec, request(HOME).cancellation(() -> true).build()).status());
            assertEquals(0, reads.get());
            assertEquals(0, model.callCount());
        }
    }

    @Test
    void twoConcurrentUsersShareRuntimeSpecAndSessionNameButNotTheirMessagesOrTraces() {
        var memory = new InMemorySessionStore();
        memory.append(HOME, 0, List.of(Message.user("alice-only")));
        memory.append(BOB, 0, List.of(Message.user("bob-only")));
        var loading = new CountDownLatch(2);
        var modeling = new CountDownLatch(2);
        var store = store(key -> {
            loading.countDown();
            await(loading);
            return memory.load(key);
        }, memory);
        Function<ScriptedChatModel.Call, ModelResponse> reply = call -> {
            modeling.countDown();
            await(modeling);
            var messages = call.request().messages();
            assertEquals(2, messages.size());
            assertEquals(Message.user("now"), messages.getLast());
            return ModelResponse.text(messages.getFirst().text());
        };
        var model = ScriptedChatModel.builder().respond(reply).respond(reply).build();
        var spec = agent(model);
        var traces = new InMemoryTraceStore(2);
        try (var runtime = AgentRuntime.builder().sessionStore(store).telemetry(Telemetry.metadata(traces)).build()) {
            var alice = runtime.start(spec, request(HOME).build(), ignored -> {});
            var bob = runtime.start(spec, request(BOB).onText(ignored -> {}).build(), ignored -> {});
            assertEquals("alice-only", alice.await().output());
            assertEquals("bob-only", bob.await().output());
            assertEquals(RunStatus.COMPLETED, alice.status());
            assertEquals(RunStatus.COMPLETED, bob.status());
            assertNotEquals(alice.runId(), bob.runId());
            assertTrue(traces.find(HOME, alice.runId()).isPresent());
            assertTrue(traces.find(BOB, bob.runId()).isPresent());
            assertTrue(traces.find(HOME, bob.runId()).isEmpty());
            assertTrue(traces.find(BOB, alice.runId()).isEmpty());
            model.assertExhausted();
        }
    }

    @Test
    void cancellingDuringLoadDiscardsEitherTheLoadedSnapshotOrTheLoadError() {
        for (boolean fails : List.of(true, false)) {
            var events = new ArrayList<RunEvent>();
            var diagnostics = new ArrayList<RuntimeException>();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var model = ScriptedChatModel.of();
            var store = store(key -> {
                entered.countDown();
                await(release);
                if (fails) {
                    throw new AssertionError("private-fault");
                }
                return Session.empty(key);
            }, null);
            try (var runtime = AgentRuntime.builder().sessionStore(store)
                    .diagnostics((id, error) -> diagnostics.add(error)).build()) {
                var handle = runtime.start(agent(model), request(HOME).build(), events::add);
                try {
                    await(entered);
                    assertEquals(List.of(new RunEvent.Started(handle.runId())), events);
                    assertTrue(handle.cancel());
                } finally {
                    release.countDown();
                }
                assertEquals(RunStatus.CANCELLED, handle.await().status());
                assertEquals(List.of(new RunEvent.Started(handle.runId()),
                        new RunEvent.Terminal(handle.runId(), RunStatus.CANCELLED, 0)), events);
                assertTrue(diagnostics.isEmpty());
                assertEquals(0, model.callCount());
            }
        }
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(10, TimeUnit.SECONDS));
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }

    @Test
    void nonfatalStoreErrorsUseTheSameSafeTerminalInBlockingAndAsyncRuns() {
        for (boolean async : List.of(false, true)) {
            for (boolean confidential : List.of(false, true)) {
                var error = new java.io.IOError(new java.io.IOException("private-storage"));
                var diagnostics = new ArrayList<RuntimeException>();
                var events = new ArrayList<RunEvent>();
                var model = ScriptedChatModel.of();
                var traces = new InMemoryTraceStore(1);
                var store = store(key -> { throw error; }, null);
                try (var runtime = AgentRuntime.builder().sessionStore(store).telemetry(Telemetry.metadata(traces))
                        .diagnostics((id, cause) -> diagnostics.add(cause)).build()) {
                    var request = request(HOME).privateContext(confidential).onEvent(events::add);
                    if (async) {
                        request.onText(ignored -> {});
                    }
                    var input = request.build();
                    var result = async ? runtime.start(agent(model), input, ignored -> {}).await()
                            : runtime.run(agent(model), input);
                    assertEquals(RunStatus.FAILED, result.status());
                    assertEquals(RunFailure.SESSION_LOAD_ERROR, result.failure().orElseThrow());
                    assertEquals(List.of(new RunEvent.Started(result.runId()),
                            new RunEvent.Terminal(result.runId(), RunStatus.FAILED, 0)), events);
                    var trace = traces.find(HOME, result.runId()).orElseThrow();
                    assertEquals(result.failure(), trace.failure());
                    assertFalse((result.toString() + TraceCodec.encode(trace) + events).contains("private-"));
                    assertEquals(0, model.callCount());
                    assertEquals(confidential ? 0 : 1, diagnostics.size());
                    if (!confidential) {
                        assertSame(error, diagnostics.getFirst().getCause());
                    }
                }
            }
        }
    }

    @Test
    void fatalVmErrorsAreNotTranslatedIntoStoreFailures() {
        var error = new InternalError("fatal");
        var store = store(key -> { throw error; }, null);
        try (var runtime = AgentRuntime.builder().sessionStore(store).build()) {
            assertSame(error, assertThrows(InternalError.class, () ->
                    runtime.run(agent(ScriptedChatModel.of()), request(HOME).build())));
        }
    }

    @Test
    void aValueEqualStoredKeyCannotReplaceTheAuthenticatedIdentityObject() {
        record Empty() {}
        var memory = new InMemorySessionStore();
        memory.append(HOME, 0, List.of(Message.user("then")));
        var current = new RunIdentity(ALICE.tenantId(), ALICE.userId());
        assertNotSame(current, ALICE);
        var checks = new ArrayList<ToolAccess>();
        var handlers = new ArrayList<ToolContext>();
        var tool = Tool.define("inspect", "inspect", Empty.class, String.class, (context, input) -> {
            handlers.add(context);
            return "ok";
        });
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("1", "inspect", "{}"))),
                ModelResponse.text("done"));
        var spec = AgentSpec.builder().name("bot").model(model).tools(tool).build();
        var input = request(HOME).identity(current).build();
        try (var runtime = AgentRuntime.builder().sessionStore(memory).authorization(access -> {
            checks.add(access);
            return true;
        }).build()) {
            assertEquals(RunStatus.COMPLETED, runtime.run(spec, input).status());
            assertEquals(List.of(Message.user("then"), input.input()), model.calls().getFirst().request().messages());
            assertEquals(1, handlers.size());
            assertSame(current, handlers.getFirst().identity());
            assertTrue(checks.stream().anyMatch(ToolAccess::discovery));
            assertTrue(checks.stream().anyMatch(access -> !access.discovery()));
            checks.forEach(access -> assertSame(current, access.context().identity()));
        }
    }
}
