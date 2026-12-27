package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.DelegationCatalog.*;
import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class DelegationAuthorizationTest {
    private static final String SECRET = "private-child-answer";

    @Test
    void onlyThePublishedToolAndConcreteTargetAreRequired() {
        var writer = ScriptedChatModel.of(ModelResponse.text("allowed"));
        var hidden = ScriptedChatModel.of();
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(
                task("a", "writer", "first", false), task("b", "critic", "second", true),
                task("c", "unknown", "third", false))), ModelResponse.text("done"));
        var spec = parent(model).delegations(
                Delegation.to(child(writer).build()).description("public draft").build(),
                Delegation.to(target("critic", hidden).build()).description("hidden review").build()).build();
        var candidates = new ArrayList<String>();
        var events = new ArrayList<RunEvent>();
        try (var app = AgentRuntime.builder().authorization(a -> {
            if (a.discovery()) {
                candidates.add(a.toolName() + "/" + a.target().orElse("missing"));
            }
            return DELEGATE.equals(a.toolName()) && a.target().filter("writer"::equals).isPresent();
        }).build()) {
            var result = app.run(spec, request().onEvent(events::add).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(1, result.children().size());
            assertEquals(List.of(new ToolAction("a", new ToolResult.Success("allowed")),
                    denied("b", TOOL_TARGET_NOT_ALLOWED), denied("c", TOOL_TARGET_NOT_ALLOWED)),
                    result.steps().getFirst().toolResults());
            assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 1, 2, TOOL_TARGET_NOT_ALLOWED),
                    new RunEvent.ToolDenied(result.runId(), 1, 3, TOOL_TARGET_NOT_ALLOWED)), denials(events));
        }
        assertEquals(List.of(DELEGATE + "/writer", DELEGATE + "/critic", GET_RESULT + "/writer", STEER + "/writer"),
                candidates.stream().distinct().toList());
        var tools = model.calls().getFirst().request().tools();
        assertEquals(1, tools.size());
        var schema = tools.getFirst();
        assertEquals(DELEGATE, schema.name());
        assertTrue(schema.description().contains("public draft"));
        assertFalse(schema.description().contains("private instruction"));
        assertFalse(schema.description().contains("critic"));
        assertFalse(schema.description().contains("hidden review"));
        var fields = (Map<?, ?>) schema.parameters().definition().get("properties");
        assertEquals(List.of("writer"), ((Map<?, ?>) fields.get("target")).get("enum"));
        assertEquals(List.of("target", "task"), schema.parameters().definition().get("required"));
        assertTrue(fields.containsKey("background"));
        writer.assertExhausted();
        hidden.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void ordinaryCatalogsAndHandWrittenLoopsCannotExecuteDelegation() {
        var kid = ScriptedChatModel.of();
        var model = ScriptedChatModel.of(call("direct", "writer"), ModelResponse.text("done"));
        var normal = Tool.define("normal", "normal", Empty.class, String.class, (ctx, args) -> "ok");
        var spec = parent(model).tools(normal).delegates(child(kid).build()).build();
        var input = request().build();
        var run = new Run(spec, input, Session.empty(SessionKey.of(spec, input)));
        assertEquals(List.of(normal.schema()), spec.tools().schemas());
        assertNull(spec.tools().find("writer"));
        for (String name : RESERVED) {
            assertNull(spec.tools().find(name));
        }
        var context = new ToolContext(run);
        var delegate = spec.delegations().delegate();
        assertThrows(IllegalStateException.class, () -> delegate.invoke(context,
                task("id", "writer", "draft", false).arguments()));
        for (var control : CONTROLS) {
            var args = control.schema().name().equals(STEER) ? steer("s", "id", "hello") : query("q", "id", true);
            assertThrows(IllegalStateException.class, () -> control.invoke(context, args.arguments()));
        }
        assertTrue(run.children.finish().isEmpty());
        var empty = ScriptedChatModel.of(ModelResponse.text("no children"));
        try (var app = AgentRuntime.builder().authorization(a -> true).build()) {
            var result = app.run(spec, input);
            assertEquals(List.of(denied("direct", TOOL_NOT_AVAILABLE)), result.steps().getFirst().toolResults());
            assertTrue(result.children().isEmpty());
            assertEquals("no children", app.run(parent(empty).build(), input).output());
        }
        assertTrue(empty.calls().getFirst().request().tools().isEmpty());
        model.assertExhausted();
        empty.assertExhausted();
        kid.assertExhausted();
    }

    @Test
    void eachControlUsesItsOwnTargetSnapshotAndDoesNotConsumeOtherRecords() {
        var writer = ScriptedChatModel.of(ModelResponse.text("allowed"));
        var critic = ScriptedChatModel.of(ModelResponse.text("review"));
        var expanded = new AtomicBoolean();
        var attempts = new ArrayList<ToolAccess>();
        var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
                task("a", "writer", "a", true), task("b", "critic", "b", true))))
                .respond(c -> {
                    var messages = c.request().messages();
                    String a = messages.get(messages.size() - 2).text();
                    String b = messages.getLast().text();
                    expanded.set(true);
                    return ModelResponse.tools(List.of(query("bad", b, true), steer("hidden", a, "no"),
                            query("good", a, true)));
                }).reply(ModelResponse.text("hold")).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(writer).build(), target("critic", critic).build()).build();
        try (var app = AgentRuntime.builder().authorization(a -> expanded.get() || DELEGATE.equals(a.toolName())
                || GET_RESULT.equals(a.toolName()) && a.target().filter("writer"::equals).isPresent())
                .onToolAttempt(attempts::add).build()) {
            var result = app.run(spec, request().build());
            assertEquals("done", result.output());
            var tools = model.calls().get(1).request().tools();
            assertEquals(List.of(DELEGATE, GET_RESULT), tools.stream().map(t -> t.name()).toList());
            var fields = (Map<?, ?>) tools.getFirst().parameters().definition().get("properties");
            assertEquals(List.of("writer", "critic"), ((Map<?, ?>) fields.get("target")).get("enum"));
            assertEquals(List.of(denied("bad", TOOL_TARGET_NOT_FOUND), denied("hidden", TOOL_NOT_AVAILABLE),
                    new ToolAction("good", new ToolResult.Success("allowed"))), result.steps().get(1).toolResults());
            assertEquals(List.of("a", "b", "good"), attempts.stream().map(a -> a.callId().orElseThrow()).toList());
            assertEquals(result.children().getFirst().link().runId(), attempts.getLast().childRunId().orElseThrow());
            assertEquals("writer", attempts.getLast().target().orElseThrow());
            assertTrue(model.calls().getLast().request().messages().getLast().text().contains("review"));
        }
        model.assertExhausted();
        writer.assertExhausted();
        critic.assertExhausted();
    }

    @Test
    void onlyTheOwningParentCanControlAnActiveBackgroundRecord() {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var id = new AtomicReference<String>();
        var kid = ScriptedChatModel.builder().respond(c -> {
            entered.countDown();
            awaitLatch(release);
            return ModelResponse.text(SECRET);
        }).build();
        var owner = ScriptedChatModel.of(delegate(true), ModelResponse.text("hold"), ModelResponse.text("done"));
        var writer = child(kid).build();
        var controls = new AtomicInteger();
        try (var app = AgentRuntime.builder().authorization(a -> true).onToolAttempt(a -> {
            if (!DELEGATE.equals(a.toolName())) {
                controls.incrementAndGet();
            }
        }).build()) {
            var input = request().onChildProgress(p -> id.set(p.link().runId().toString())).build();
            var handle = app.start(parent(owner).delegates(writer).build(), input, e -> {});
            try {
                awaitLatch(entered);
                for (var identity : List.of(OWNER, new RunIdentity("tenant", "other"))) {
                    var other = ScriptedChatModel.of(ModelResponse.tools(List.of(
                            query("q", id.get(), false), steer("s", id.get(), "injected"),
                            query("forged", "unknown", true))), ModelResponse.text("done"));
                    var result = app.run(parent(other).delegates(writer).build(), request().identity(identity).build());
                    assertEquals("done", result.output());
                    assertEquals(List.of(denied("q", TOOL_TARGET_NOT_FOUND), denied("s", TOOL_TARGET_NOT_FOUND),
                            denied("forged", TOOL_TARGET_NOT_FOUND)), result.steps().getFirst().toolResults());
                    assertTrue(result.children().isEmpty());
                    other.assertExhausted();
                }
                assertEquals(0, controls.get());
            } finally {
                release.countDown();
            }
            assertEquals(RunStatus.COMPLETED, handle.await().status());
            assertTrue(owner.calls().getLast().request().messages().getLast().text().contains(SECRET));
        }
        kid.assertExhausted();
        owner.assertExhausted();
    }

    private static ToolAction denied(String call, ToolResult.DenialCode code) {
        return new ToolAction(call, new ToolResult.Denied(code));
    }

    private static List<RunEvent.ToolDenied> denials(List<RunEvent> events) {
        return events.stream().filter(RunEvent.ToolDenied.class::isInstance).map(RunEvent.ToolDenied.class::cast).toList();
    }

    private enum RevokeAt { RESPONSE, ATTEMPT, GUARD, START, SUBMITTED }

    @Test
    void revocationBeforeAndAfterRegistrationHasDistinctProgress() {
        for (var when : RevokeAt.values()) {
            var granted = new AtomicBoolean(true);
            var attempts = new AtomicInteger();
            var guards = new AtomicInteger();
            var laterGuards = new AtomicInteger();
            var model = ScriptedChatModel.builder().respond(c -> {
                if (when == RevokeAt.RESPONSE) {
                    granted.set(false);
                }
                return delegate(true);
            }).reply(ModelResponse.text("done")).build();
            var kid = ScriptedChatModel.of();
            var events = new ArrayList<RunEvent>();
            var progress = new CopyOnWriteArrayList<ChildProgress>();
            var spec = parent(model).delegates(child(kid).build()).build();
            try (var app = AgentRuntime.builder().authorization(a -> !a.discovery() || granted.get())
                    .onToolAttempt(a -> {
                        attempts.incrementAndGet();
                        if (when == RevokeAt.ATTEMPT) {
                            granted.set(false);
                        }
                    }).beforeToolCall(a -> {
                        guards.incrementAndGet();
                        if (when == RevokeAt.GUARD) {
                            granted.set(false);
                        }
                        return true;
                    }).beforeToolCall(a -> laterGuards.incrementAndGet() > 0).build()) {
                var result = app.run(spec, request().onEvent(e -> {
                    events.add(e);
                    if (when == RevokeAt.START && e instanceof RunEvent.ToolStarted) {
                        granted.set(false);
                    }
                }).onChildProgress(p -> {
                    progress.add(p);
                    if (when == RevokeAt.SUBMITTED && p.event().isEmpty()) {
                        granted.set(false);
                    }
                }).build());
                assertEquals("done", result.output(), when.name());
                assertEquals(when == RevokeAt.RESPONSE ? 0 : 1, attempts.get(), when.name());
                assertEquals(when == RevokeAt.RESPONSE || when == RevokeAt.ATTEMPT ? 0 : 1, guards.get(), when.name());
                boolean started = when == RevokeAt.START || when == RevokeAt.SUBMITTED;
                assertEquals(started ? 1 : 0, laterGuards.get(), when.name());
                assertEquals(started ? 1 : 0, events.stream().filter(RunEvent.ToolStarted.class::isInstance).count());
                assertEquals(List.of(denied("delegate", TOOL_NOT_AVAILABLE)), result.steps().getFirst().toolResults());
                assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 1, 1, TOOL_NOT_AVAILABLE)), denials(events));
                if (when == RevokeAt.SUBMITTED) {
                    assertEquals(1, result.children().size());
                    assertUnstarted(result.children().getFirst(), progress);
                } else {
                    assertTrue(result.children().isEmpty());
                    assertTrue(progress.isEmpty());
                }
            }
            kid.assertExhausted();
            model.assertExhausted();
        }
    }

    private static void assertUnstarted(ChildRun child, List<ChildProgress> progress) {
        assertEquals(0, child.modelCalls());
        assertEquals(RunStatus.CANCELLED, child.status());
        var own = progress.stream().filter(e -> e.link().equals(child.link())).toList();
        assertEquals(2, own.size());
        assertTrue(own.getFirst().event().isEmpty());
        assertEquals(new RunEvent.Terminal(child.link().runId(), RunStatus.CANCELLED, 0),
                own.getLast().event().orElseThrow());
    }

    @Test
    void revokedWhileQueuedSkipsTheChildAndReportsTheOriginalPositionOnce() {
        var occupied = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var granted = new AtomicBoolean(true);
        var first = ScriptedChatModel.builder().respond(c -> {
            occupied.countDown();
            awaitLatch(release);
            return ModelResponse.text("kept");
        }).build();
        var calls = new AtomicInteger();
        var probe = Tool.define("probe", "probe", Empty.class, String.class, (ctx, input) -> {
            calls.incrementAndGet();
            return "unexpected";
        });
        var queued = ScriptedChatModel.of(call("probe-call", "probe"), ModelResponse.text(SECRET));
        var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
                task("first", "writer", "first", true), task("second", "critic", "second", true))))
                .respond(c -> {
                    awaitLatch(occupied);
                    granted.set(false);
                    release.countDown();
                    return ModelResponse.text("hold");
                }).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(first).build(), target("critic", queued).tools(probe).build()).build();
        var traces = new InMemoryTraceStore(8);
        var progress = new CopyOnWriteArrayList<ChildProgress>();
        var events = new ArrayList<RunEvent>();
        try (var app = AgentRuntime.builder().maxParallelChildren(1).telemetry(Telemetry.metadata(traces))
                .authorization(a -> granted.get() || !a.target().filter("critic"::equals).isPresent()
                        || a.childRunId().isEmpty()).build()) {
            var result = app.run(spec, request().onChildProgress(progress::add).onEvent(events::add).build());
            assertEquals("done", result.output());
            assertEquals(2, result.children().size());
            var child = result.children().getLast();
            assertUnstarted(child, progress);
            var id = child.link().runId();
            assertEquals(new ToolAction("second", new ToolResult.Success(id.toString())),
                    result.steps().getFirst().toolResults().getLast());
            var trace = traces.find(new SessionKey(OWNER, "critic", "home"), id).orElseThrow();
            assertEquals(RunStatus.CANCELLED, trace.status());
            assertEquals(0, trace.completedSteps());
            assertEquals(0, calls.get());
            assertEquals(0, queued.callCount());
            var messages = model.calls().getLast().request().messages();
            assertTrue(messages.get(messages.size() - 2).text().contains("kept"));
            assertEquals(joined(child, "DENIED", "TOOL_DENIED"), messages.getLast());
            assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 1, 2, TOOL_DENIED)), denials(events));
            assertEquals(2, events.stream().filter(RunEvent.ToolFinished.class::isInstance).count());
        } finally {
            release.countDown();
        }
        first.assertExhausted();
        model.assertExhausted();
    }

    private static Message joined(ChildRun child, String status, String value) {
        return Message.user("[Delegated result]\n" + StoredJson.write(List.of(child.link().runId().toString(), status, value)));
    }

    @Test
    void revokingForegroundAndSteerInsideGuardsPreventsBothActions() {
        var started = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var writer = ScriptedChatModel.builder().respond(c -> {
            started.countDown();
            awaitLatch(release);
            return call("work", "work");
        }).reply(ModelResponse.text("kept")).build();
        var work = Tool.define("work", "work", Empty.class, String.class, (ctx, args) -> "ok");
        var critic = ScriptedChatModel.of();
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c -> {
            awaitLatch(started);
            return ModelResponse.tools(List.of(steer("s", c.request().messages().getLast().text(), "blocked"),
                    task("f", "critic", "blocked", false)));
        }).respond(c -> {
            release.countDown();
            return ModelResponse.text("hold");
        }).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(writer).tools(work).build(), target("critic", critic).build()).build();
        var blocked = java.util.concurrent.ConcurrentHashMap.<String>newKeySet();
        var events = new CopyOnWriteArrayList<RunEvent>();
        var transformed = new CopyOnWriteArrayList<String>();
        try (var app = AgentRuntime.builder().maxParallelTools(2)
                .authorization(a -> !blocked.contains(a.callId().orElse("")))
                .beforeToolCall(a -> {
                    String id = a.callId().orElseThrow();
                    if (id.equals("s") || id.equals("f")) {
                        blocked.add(id);
                    }
                    return true;
                }).afterToolCall((a, value) -> {
                    transformed.add(a.callId().orElseThrow());
                    return value;
                }).build()) {
            var result = app.run(spec, request().onEvent(events::add).build());
            assertEquals("done", result.output());
            assertEquals(1, result.children().size());
            assertEquals(List.of(denied("s", TOOL_DENIED), denied("f", TOOL_DENIED)), result.steps().get(1).toolResults());
            assertEquals(2, denials(events).size());
            assertTrue(events.stream().noneMatch(e -> e instanceof RunEvent.ToolStarted s && s.number() == 2));
            assertEquals(List.of("delegate"), transformed);
            assertFalse(writer.calls().getLast().request().messages().contains(Message.user("blocked")));
            assertTrue(model.calls().getLast().request().messages().getLast().text().contains("kept"));
        } finally {
            release.countDown();
        }
        model.assertExhausted();
        writer.assertExhausted();
        critic.assertExhausted();
    }

    @Test
    void losingTheOriginalGrantDuringAReadBlocksBothPathsAndKeepsDiagnosticsPrivate() {
        for (boolean streaming : List.of(false, true)) {
            for (boolean throwing : List.of(false, true)) {
                verifyRefusedRead(streaming, throwing);
            }
        }
    }

    private static void verifyRefusedRead(boolean streaming, boolean throwing) {
        var driver = Thread.currentThread();
        var reading = new CountDownLatch(1);
        var revoked = new AtomicBoolean();
        var callbacks = new AtomicInteger();
        var kid = ScriptedChatModel.builder().respond(c -> {
            awaitLatch(reading);
            awaitTimedWait(driver);
            return ModelResponse.text(SECRET);
        }).build();
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c ->
                ModelResponse.tools(List.of(query("read", c.request().messages().getLast().text(), true))))
                .reply(ModelResponse.text("hold")).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        var sessions = new InMemorySessionStore();
        var traces = new InMemoryTraceStore(8);
        var events = new ArrayList<RunEvent>();
        var progress = new CopyOnWriteArrayList<ChildProgress>();
        var text = new StringBuilder();
        var request = request().allowContentRecording(true).onEvent(e -> {
            events.add(e);
            if (e instanceof RunEvent.ToolStarted start && start.number() == 2) {
                reading.countDown();
            }
        }).onChildProgress(p -> {
            progress.add(p);
            if (p.event().orElse(null) instanceof RunEvent.Terminal) {
                revoked.set(true);
            }
        });
        if (streaming) {
            request.onText(text::append);
        }
        var input = request.build();
        try (var app = AgentRuntime.builder().sessionStore(sessions).authorization(a -> {
            if (DELEGATE.equals(a.toolName()) && a.childRunId().isPresent() && revoked.get()) {
                if (throwing) {
                    throw new IllegalStateException("private-policy");
                }
                return false;
            }
            return true;
        }).afterToolCall((a, value) -> {
            callbacks.incrementAndGet();
            return value;
        }).diagnostics((id, failure) -> callbacks.incrementAndGet())
                .telemetry(Telemetry.recording(traces, (owner, field, raw) -> {
                    callbacks.incrementAndGet();
                    return raw;
                })).build()) {
            var result = app.run(spec, input);
            assertEquals("done", result.output());
            var child = result.children().getFirst();
            assertEquals(RunStatus.COMPLETED, child.status());
            var code = throwing ? TOOL_AUTH_ERROR : TOOL_DENIED;
            assertEquals(List.of(denied("read", code)), result.steps().get(1).toolResults());
            assertEquals(Message.toolResult("read", code.name()), model.calls().get(2).request().messages().getLast());
            assertEquals(joined(child, "DENIED", code.name()), model.calls().getLast().request().messages().getLast());
            assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 2, 1, code),
                    new RunEvent.ToolDenied(result.runId(), 1, 1, code)), denials(events));
            var key = SessionKey.of(spec, input);
            var saved = sessions.load(key).transcript().entries();
            assertTrue(saved.contains(Message.toolResult("read", code.name())));
            assertFalse(saved.contains(joined(child, "DENIED", code.name())));
            var outer = traces.find(key, result.runId()).orElseThrow();
            var inner = traces.find(new SessionKey(OWNER, "writer", "home"), child.link().runId()).orElseThrow();
            var view = events.toString() + progress + result + text + TraceCodec.encode(inner) + TraceCodec.encode(outer);
            for (String marker : List.of(SECRET, "private-policy")) {
                assertFalse(view.contains(marker));
                assertTrue(saved.stream().noneMatch(m -> m.text().contains(marker)));
                assertTrue(model.calls().stream().flatMap(c -> c.request().messages().stream())
                        .noneMatch(m -> m.text().contains(marker)));
            }
            assertEquals(0, callbacks.get());
            assertTrue(model.calls().stream().allMatch(c -> c.streaming() == streaming));
            assertEquals(streaming, kid.calls().getFirst().streaming());
        }
        model.assertExhausted();
        kid.assertExhausted();
    }

    @Test
    void refusingOnlyTheWaitingReadLeavesTheSameRecordForAnotherReader() {
        var driver = Thread.currentThread();
        var reading = new CountDownLatch(1);
        var finished = new AtomicBoolean();
        var id = new AtomicReference<String>();
        var kid = ScriptedChatModel.builder().respond(c -> {
            awaitLatch(reading);
            awaitTimedWait(driver);
            return ModelResponse.text("kept");
        }).build();
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c -> {
            id.set(c.request().messages().getLast().text());
            return ModelResponse.tools(List.of(query("blocked", id.get(), true)));
        }).respond(c -> ModelResponse.tools(List.of(query("ok", id.get(), true), query("again", id.get(), false))))
                .reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        var transformed = new ArrayList<String>();
        try (var app = AgentRuntime.builder().authorization(a -> !finished.get() || !GET_RESULT.equals(a.toolName())
                || !a.callId().filter("blocked"::equals).isPresent()).afterToolCall((a, value) -> {
            transformed.add(a.callId().orElseThrow());
            return value;
        }).build()) {
            var result = app.run(spec, request().onEvent(e -> {
                if (e instanceof RunEvent.ToolStarted start && start.number() == 2) {
                    reading.countDown();
                }
            }).onChildProgress(p -> {
                if (p.event().orElse(null) instanceof RunEvent.Terminal) {
                    finished.set(true);
                }
            }).build());
            assertEquals("done", result.output());
            assertEquals(List.of(denied("blocked", TOOL_DENIED)), result.steps().get(1).toolResults());
            assertEquals(List.of(new ToolAction("ok", new ToolResult.Success("kept")),
                    denied("again", TOOL_TARGET_NOT_FOUND)), result.steps().get(2).toolResults());
            assertEquals(List.of("ok"), transformed);
        }
        model.assertExhausted();
        kid.assertExhausted();
    }

    @Test
    void withdrawalDuringControlAuthorizationStopsPublicationOfTheTransformedAnswer() {
        var transformed = new AtomicBoolean();
        var revoked = new AtomicBoolean();
        var kid = ScriptedChatModel.of(ModelResponse.text(SECRET));
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c ->
                ModelResponse.tools(List.of(query("read", c.request().messages().getLast().text(), true))))
                .reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).build()).build();
        try (var app = AgentRuntime.builder().authorization(a -> {
            if (GET_RESULT.equals(a.toolName()) && a.childRunId().isPresent() && transformed.get()) {
                revoked.set(true);
            }
            return !revoked.get() || !DELEGATE.equals(a.toolName()) || a.childRunId().isEmpty();
        }).afterToolCall((a, value) -> {
            transformed.set(true);
            return value;
        }).build()) {
            var result = app.run(spec, request().build());
            assertTrue(revoked.get());
            assertEquals(List.of(denied("read", TOOL_DENIED)), result.steps().get(1).toolResults());
            assertEquals("done", result.output());
            assertEquals(Message.toolResult("read", "TOOL_DENIED"), model.calls().getLast().request().messages().getLast());
        }
        model.assertExhausted();
        kid.assertExhausted();
    }

    @Test
    void normalAndGraceJoinsCheckBothTheSubmittedAndBoundArgumentsOfTheOriginalRecord() {
        for (boolean grace : List.of(false, true)) {
            verifyJoin(grace, List.of("background", "task", "target"));
            verifyJoin(grace, List.of("target", "task", "background"));
        }
    }

    private static void verifyJoin(boolean grace, List<String> deniedOrder) {
        var driver = Thread.currentThread();
        var collecting = new CountDownLatch(1);
        var terminal = new CountDownLatch(1);
        var completed = new AtomicReference<ChildLink>();
        var deniedCalls = new AtomicInteger();
        var events = new ArrayList<RunEvent>();
        var kid = ScriptedChatModel.builder().respond(c -> {
            if (grace) {
                awaitLatch(collecting);
                awaitTimedWait(driver);
            }
            return ModelResponse.text(SECRET);
        }).build();
        // Distinguish equal maps by iteration order. Binding uses the record's field order.
        var spawn = new ToolCall("original", DELEGATE, "{\"background\":true,\"task\":\"draft\",\"target\":\"writer\"}");
        var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(spawn))).respond(c -> {
            if (!grace) {
                awaitLatch(terminal);
            }
            return ModelResponse.text("hold");
        }).reply(ModelResponse.text("done")).build();
        var spec = parent(model).maxSteps(grace ? 2 : 3).graceTurns(grace ? 1 : 0).delegates(child(kid).build()).build();
        try (var app = AgentRuntime.builder().authorization(a -> {
            var link = completed.get();
            if (link != null && DELEGATE.equals(a.toolName()) && "writer".equals(a.target().orElse(null))
                    && "original".equals(a.callId().orElse(null)) && link.runId().equals(a.childRunId().orElse(null))
                    && a.arguments().equals(Map.of("target", "writer", "task", "draft", "background", true))
                    && deniedOrder.equals(List.copyOf(a.arguments().keySet()))) {
                deniedCalls.incrementAndGet();
                return false;
            }
            return true;
        }).build()) {
            var result = app.run(spec, request().onEvent(e -> {
                events.add(e);
                if (e instanceof RunEvent.StepFinished end && end.number() == 2) {
                    collecting.countDown();
                }
            }).onChildProgress(p -> {
                if (p.event().orElse(null) instanceof RunEvent.Terminal) {
                    completed.set(p.link());
                    terminal.countDown();
                }
            }).build());
            assertEquals("done", result.output());
            var child = result.children().getFirst();
            assertEquals(RunStatus.COMPLETED, child.status());
            assertEquals(1, deniedCalls.get());
            assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 1, 1, TOOL_DENIED)), denials(events));
            var messages = model.calls().getLast().request().messages();
            var refusal = joined(child, "DENIED", "TOOL_DENIED");
            assertEquals(refusal, messages.get(messages.size() - (grace ? 2 : 1)));
            assertEquals(1, messages.stream().filter(refusal::equals).count());
            assertTrue(model.calls().stream().flatMap(c -> c.request().messages().stream())
                    .noneMatch(m -> m.text().contains(SECRET)));
        }
        model.assertExhausted();
        kid.assertExhausted();
    }

    @Test
    void simultaneousCompletionDuringAnotherReadSurvivesUntilItsOwnJoin() {
        var reading = new CountDownLatch(1);
        var firstReady = new CountDownLatch(1);
        var secondReady = new CountDownLatch(1);
        var writer = ScriptedChatModel.of(ModelResponse.text("kept"));
        var critic = ScriptedChatModel.of();
        var model = ScriptedChatModel.builder().reply(ModelResponse.tools(List.of(
                task("a", "writer", "draft", true), task("b", "critic", "review", true))))
                .respond(c -> {
                    awaitLatch(firstReady);
                    var messages = c.request().messages();
                    return ModelResponse.tools(List.of(query("get", messages.get(messages.size() - 2).text(), true)));
                }).reply(ModelResponse.text("hold")).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(writer).build(), target("critic", critic).build()).build();
        try (var app = AgentRuntime.builder().maxParallelChildren(2).authorization(a -> {
            if (GET_RESULT.equals(a.toolName()) && a.childRunId().isPresent()) {
                reading.countDown();
                awaitLatch(secondReady);
            }
            return true;
        }).tokenBudget(TokenBudget.reserveOutput(10, (m, config, input, stream) -> {
            if (m == critic) {
                awaitLatch(reading);
                return 8190;
            }
            return 10;
        })).build()) {
            var result = app.run(spec, request().onChildProgress(p -> {
                if (p.event().orElse(null) instanceof RunEvent.Terminal) {
                    (p.link().position() == 1 ? firstReady : secondReady).countDown();
                }
            }).build());
            assertEquals("done", result.output());
            var second = result.children().getLast();
            assertEquals(RunStatus.BUDGET_EXCEEDED, second.status());
            assertEquals(0, second.modelCalls());
            var read = Message.toolResult("get", "kept");
            var joined = joined(second, "FAILED", "BUDGET_EXCEEDED");
            var before = model.calls().get(2).request().messages();
            assertEquals(read, before.getLast());
            assertFalse(before.contains(joined));
            var after = model.calls().getLast().request().messages();
            assertEquals(joined, after.getLast());
            assertEquals(1, after.stream().filter(joined::equals).count());
            assertEquals(1, after.stream().filter(m -> m.text().contains("kept")).count());
        }
        model.assertExhausted();
        writer.assertExhausted();
        critic.assertExhausted();
    }

    @Test
    void childStartListenersCanStillPreventTheActualModelOrToolCall() {
        for (boolean tool : List.of(false, true)) {
            for (boolean streaming : List.of(false, true)) {
                var revoked = new AtomicBoolean();
                var executed = new AtomicInteger();
                var probe = Tool.define("probe", "probe", Empty.class, String.class, (ctx, input) -> {
                    executed.incrementAndGet();
                    return SECRET;
                });
                var kid = tool ? ScriptedChatModel.of(call("test", "probe")) : ScriptedChatModel.of();
                var model = ScriptedChatModel.of(delegate(true), ModelResponse.text("hold"), ModelResponse.text("done"));
                var spec = parent(model).delegates(child(kid).tools(probe).build()).build();
                var input = request().onChildProgress(p -> {
                    var event = p.event().orElse(null);
                    if (tool ? event instanceof RunEvent.ToolStarted : event instanceof RunEvent.ModelStarted) {
                        revoked.set(true);
                    }
                });
                if (streaming) {
                    input.onText(ignored -> {});
                }
                try (var app = AgentRuntime.builder().authorization(a -> !revoked.get()
                        || a.childRunId().isEmpty() || !DELEGATE.equals(a.toolName()))
                        .tokenBudget(TokenBudget.reserveOutput(10, (m, config, r, stream) -> 10)).build()) {
                    var result = app.run(spec, input.build());
                    assertTrue(revoked.get());
                    assertEquals("done", result.output());
                    var child = result.children().getFirst();
                    assertEquals(RunStatus.FAILED, child.status());
                    assertEquals(tool ? 1 : 0, child.modelCalls());
                    assertEquals(0, executed.get());
                    assertEquals(joined(child, "DENIED", "TOOL_DENIED"),
                            model.calls().getLast().request().messages().getLast());
                }
                kid.assertExhausted();
                model.assertExhausted();
            }
        }
    }

    private enum ReceiptRevocation { MEASUREMENT, DISPATCH, COMMIT, DURING_READ_CHECK, DURING_DELEGATION_CHECK }

    @Test
    void anExplicitReceiptRequiresBothGrantsAtDispatchAndCommit() {
        for (var when : ReceiptRevocation.values()) {
            for (boolean streaming : List.of(false, true)) {
                verifyReceipt(when, streaming);
            }
        }
    }

    private static void verifyReceipt(ReceiptRevocation when, boolean streaming) {
        var revoked = new AtomicBoolean();
        var committing = new AtomicBoolean();
        var sessions = new InMemorySessionStore();
        var kid = ScriptedChatModel.of(ModelResponse.text(SECRET));
        var builder = ScriptedChatModel.builder().reply(delegate(true)).respond(c ->
                ModelResponse.tools(List.of(query("read", c.request().messages().getLast().text(), true))));
        var readChecked = new AtomicBoolean();
        boolean finalSent = when != ReceiptRevocation.MEASUREMENT && when != ReceiptRevocation.DISPATCH;
        if (finalSent) {
            builder.reply(ModelResponse.text("uncommitted"));
        }
        var model = builder.build();
        var spec = parent(model).delegates(child(kid).build()).build();
        var request = request().onEvent(e -> {
            if (e instanceof RunEvent.ModelStarted start && start.number() == 3 && when == ReceiptRevocation.DISPATCH) {
                revoked.set(true);
            }
            if (e instanceof RunEvent.StepFinished end && end.number() == 3) {
                committing.set(true);
                revoked.set(when == ReceiptRevocation.COMMIT);
            }
        });
        if (streaming) {
            request.onText(ignored -> {});
        }
        var input = request.build();
        try (var app = AgentRuntime.builder().sessionStore(sessions).authorization(a -> {
            if (when == ReceiptRevocation.DURING_DELEGATION_CHECK && committing.get()) {
                if (GET_RESULT.equals(a.toolName()) && a.childRunId().isPresent()) {
                    readChecked.set(true);
                }
                if (DELEGATE.equals(a.toolName()) && a.discovery() && readChecked.get()) {
                    revoked.set(true);
                }
            }
            if (a.childRunId().isEmpty()) {
                return true;
            }
            if (when == ReceiptRevocation.DURING_READ_CHECK) {
                if (committing.get() && GET_RESULT.equals(a.toolName())) {
                    revoked.set(true);
                }
                return !revoked.get() || !DELEGATE.equals(a.toolName());
            }
            return !revoked.get() || !GET_RESULT.equals(a.toolName()) || !"read".equals(a.callId().orElse(null));
        }).tokenBudget(TokenBudget.reserveOutput(10, (m, config, r, stream) -> {
            if (when == ReceiptRevocation.MEASUREMENT && r.messages().contains(Message.toolResult("read", SECRET))) {
                revoked.set(true);
            }
            return 10;
        })).build()) {
            var result = app.run(spec, input);
            assertTrue(revoked.get(), when.name());
            assertEquals(RunStatus.FAILED, result.status(), when.name());
            assertEquals(RunFailure.DELEGATION_DENIED, result.failure().orElseThrow(), when.name());
            assertEquals(0, sessions.load(SessionKey.of(spec, input)).version());
            assertEquals(finalSent ? 3 : 2, model.callCount());
            assertEquals(finalSent, model.calls().getLast().request().messages().contains(Message.toolResult("read", SECRET)));
            assertTrue(model.calls().stream().allMatch(c -> c.streaming() == streaming));
        }
        kid.assertExhausted();
        model.assertExhausted();
    }

    @Test
    void losingSteerDuringTheDelegationRecheckPreventsWritingTheMessage() throws Exception {
        verifyControlWithdrawal(true);
    }

    @Test
    void losingReadDuringTheDelegationRecheckPreservesTheNextReadersClaim() throws Exception {
        verifyControlWithdrawal(false);
    }

    private static void verifyControlWithdrawal(boolean steering) throws Exception {
        var driver = Thread.currentThread();
        var action = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var checking = new CountDownLatch(1);
        var withdrawn = new CountDownLatch(1);
        var armed = new AtomicBoolean();
        var controlChecked = new AtomicBoolean();
        var id = new AtomicReference<String>();
        var script = ScriptedChatModel.builder().respond(c -> {
            awaitLatch(action);
            if (steering) {
                awaitLatch(release);
                return call("work", "work");
            }
            awaitTimedWait(driver);
            return ModelResponse.text("kept");
        });
        if (steering) {
            script.reply(ModelResponse.text("kept"));
        }
        var kid = script.build();
        var work = Tool.define("work", "work", Empty.class, String.class, (ctx, args) -> "ok");
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c -> {
            id.set(c.request().messages().getLast().text());
            return ModelResponse.tools(List.of(steering ? steer("blocked", id.get(), "injected")
                    : query("blocked", id.get(), true)));
        }).respond(c -> {
            release.countDown();
            return ModelResponse.tools(List.of(query("allowed", id.get(), true)));
        }).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(child(kid).tools(work).build()).build();
        try (var host = java.util.concurrent.Executors.newVirtualThreadPerTaskExecutor();
             var app = AgentRuntime.builder().authorization(a -> {
                 if (Thread.currentThread() == driver && armed.get()) {
                     if (a.childRunId().isPresent() && "blocked".equals(a.callId().orElse(null))) {
                         controlChecked.set(true);
                         return withdrawn.getCount() != 0;
                     }
                     if (controlChecked.get() && DELEGATE.equals(a.toolName()) && a.discovery()) {
                         checking.countDown();
                         awaitLatch(withdrawn);
                     }
                 }
                 return true;
             }).build()) {
            var change = host.submit(() -> {
                awaitLatch(checking);
                withdrawn.countDown();
            });
            var result = app.run(spec, request().onEvent(e -> {
                if (e instanceof RunEvent.ToolStarted start && start.number() == 2) {
                    armed.set(steering);
                    action.countDown();
                }
            }).onChildProgress(p -> {
                if (!steering && p.event().orElse(null) instanceof RunEvent.Terminal) {
                    armed.set(true);
                }
            }).build());
            change.get();
            assertFalse(kid.calls().getLast().request().messages().contains(Message.user("injected")));
            assertEquals(List.of(denied("blocked", TOOL_DENIED)), result.steps().get(1).toolResults());
            assertEquals(List.of(new ToolAction("allowed", new ToolResult.Success("kept"))),
                    result.steps().get(2).toolResults());
            assertEquals("done", result.output());
        } finally {
            release.countDown();
        }
        kid.assertExhausted();
        model.assertExhausted();
    }
}
