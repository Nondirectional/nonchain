package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelDelta;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class SkillAuthorizationTest {
    private static final String BODY = "private-instruction";
    private static final ToolCall CALL = new ToolCall("private-id", "brief", "{}");
    private static final ModelResponse MORE = ModelResponse.tools(List.of(CALL));

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(new RunIdentity("org", "alice")).sessionId("shared").input("go");
    }

    private static AgentSpec spec(ChatModel model, Skill skill) {
        return AgentSpec.builder().name("bot").model(model).skills(skill).build();
    }

    private static void waitFor(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new IllegalStateException("Timed out at activation barrier");
            }
        } catch (InterruptedException interrupted) {
            throw new IllegalStateException(interrupted);
        }
    }

    @Test
    void deniedOrBrokenPoliciesNeverReadTheBodyOrInvokeOrdinaryToolHooks() {
        for (boolean discovery : List.of(true, false)) {
            for (boolean broken : List.of(true, false)) {
                for (boolean streaming : List.of(false, true)) {
                    var reads = new AtomicInteger();
                    var hooks = new AtomicInteger();
                    var events = new ArrayList<RunEvent>();
                    var recorded = new ArrayList<String>();
                    var store = new InMemoryTraceStore(1);
                    var model = ScriptedChatModel.of(MORE, ModelResponse.text("done"));
                    var spec = spec(model, Skill.of("brief", "travel", () -> BODY + reads.incrementAndGet()));
                    var request = request().onEvent(events::add).allowContentRecording(true);
                    if (streaming) {
                        request.onText(ignored -> {});
                    }
                    var input = request.build();
                    try (var app = AgentRuntime.builder().authorization(a -> {
                        if (a.discovery() != discovery) {
                            return true;
                        }
                        if (broken) {
                            throw new IllegalStateException("private-policy");
                        }
                        return false;
                    }).telemetry(Telemetry.recording(store, (key, field, text) -> {
                        recorded.add(text);
                        return text;
                    })).onToolAttempt(a -> hooks.incrementAndGet()).beforeToolCall(a -> hooks.incrementAndGet() > 0)
                            .afterToolCall((a, r) -> {
                                hooks.incrementAndGet();
                                return r;
                            }).build()) {
                        var result = app.run(spec, input);
                        assertEquals(RunStatus.COMPLETED, result.status());
                        assertEquals(0, reads.get());
                        assertEquals(0, hooks.get());
                        var code = discovery ? TOOL_NOT_AVAILABLE : broken ? TOOL_AUTH_ERROR : TOOL_DENIED;
                        assertEquals(new ToolResult.Denied(code), result.steps().getFirst().toolResults().getFirst().result());
                        assertEquals(discovery, model.calls().getFirst().request().tools().isEmpty());
                        assertEquals(List.of(Message.user("go"), MORE.asMessage(), Message.toolResult(CALL.id(), code.name())),
                                model.calls().getLast().request().messages());
                        assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 1, 1, code)), events.stream()
                                .filter(e -> e instanceof RunEvent.ToolDenied || e instanceof RunEvent.SkillActivated
                                        || e instanceof RunEvent.ToolStarted || e instanceof RunEvent.ToolFinished).toList());
                        var trace = store.find(SessionKey.of(spec, input), result.runId()).orElseThrow();
                        assertTrue(trace.spans().stream().anyMatch(s -> s.outcome() == TraceSpan.Outcome.DENIED));
                        assertFalse((TraceCodec.encode(trace) + recorded + events).contains("private-"));
                        model.assertExhausted();
                    }
                }
            }
        }
    }

    @Test
    void invalidArgumentsAndBrokenLoadersFailLocallyWithoutLeakingOrSuppressingOtherSkills() {
        var reads = new AtomicInteger();
        var calls = List.of(new ToolCall("extra", "brief", "{\"private-arg\":true}"),
                new ToolCall("trailing", "brief", "{} []"), new ToolCall("array", "brief", "[]"),
                new ToolCall("blank", "blank", "{}"), new ToolCall("null", "absent", "{}"),
                new ToolCall("throws", "broken", "{}"), new ToolCall("dependency", "dependency", "{}"),
                new ToolCall("valid", "brief", ""));
        var model = ScriptedChatModel.of(ModelResponse.tools(calls), ModelResponse.text("done"));
        var spec = AgentSpec.builder().name("bot").model(model).skills(
                Skill.of("brief", "brief", () -> BODY + reads.incrementAndGet()),
                Skill.of("blank", "blank", () -> " "), Skill.of("absent", "absent", () -> null),
                Skill.of("broken", "bad", () -> { throw new IllegalStateException("private-load"); }),
                Skill.of("dependency", "bad", () -> { throw new CancellationException("private-future"); })).build();
        var events = new ArrayList<RunEvent>();
        var errors = new ArrayList<RuntimeException>();
        try (var app = AgentRuntime.builder().authorization(a -> true).maxParallelTools(3)
                .diagnostics((id, e) -> errors.add(e)).build()) {
            var result = app.run(spec, request().onEvent(events::add).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(1, reads.get());
            var actions = result.steps().getFirst().toolResults();
            assertEquals(calls.size(), actions.size());
            assertTrue(actions.subList(0, 7).stream().allMatch(a -> new ToolResult.Failed().equals(a.result())));
            assertEquals(new ToolResult.Success("Skill brief 已加载"), actions.getLast().result());
            assertEquals(Message.system(BODY + "1"), model.calls().getLast().request().messages().getLast());
            assertEquals(List.of(new RunEvent.SkillActivated(result.runId(), 1, 8)),
                    events.stream().filter(RunEvent.SkillActivated.class::isInstance).toList());
            assertTrue(errors.isEmpty());
            assertFalse(events.toString().contains("private-"));
        }
    }

    @Test
    void revokedWhileLoadingDoesNotDeliverAndCancellationDoesNotAllowAnotherRound() {
        for (boolean cancel : List.of(false, true)) {
            var allowed = new AtomicBoolean(true);
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var events = new ArrayList<RunEvent>();
            var model = ScriptedChatModel.of(MORE, ModelResponse.text("done"));
            var spec = spec(model, Skill.of("brief", "brief", () -> {
                entered.countDown();
                waitFor(release);
                return BODY;
            }));
            try (var app = AgentRuntime.builder().authorization(a -> a.discovery() || allowed.get()).build()) {
                var handle = app.start(spec, request().build(), events::add);
                try {
                    waitFor(entered);
                    if (cancel) {
                        assertTrue(handle.cancel());
                    } else {
                        allowed.set(false);
                    }
                } finally {
                    release.countDown();
                }
                var result = handle.await();
                assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.COMPLETED, result.status());
                assertEquals(cancel ? 1 : 2, model.callCount());
                var action = result.steps().getFirst().toolResults().getFirst();
                assertEquals(cancel ? new ToolResult.Cancelled() : new ToolResult.Denied(TOOL_DENIED), action.result());
                assertTrue(events.stream().noneMatch(RunEvent.SkillActivated.class::isInstance));
                assertFalse(events.toString().contains("private-"));
                assertTrue(model.calls().stream().flatMap(c -> c.request().messages().stream())
                        .noneMatch(m -> m.text().contains(BODY)));
            }
        }
    }

    @Test
    void laterRevocationDiscardsTheInstructionEvenIfThePermissionReturns() {
        for (boolean revokeDiscovery : List.of(false, true)) {
            var granted = new AtomicBoolean(true);
            var next = new ToolCall("later", "missing", "{}");
            var model = ScriptedChatModel.of(MORE, ModelResponse.tools(List.of(next)), ModelResponse.text("done"));
            var spec = spec(model, Skill.of("brief", "description", BODY));
            var input = request().onEvent(e -> {
                if (e instanceof RunEvent.SkillActivated) {
                    granted.set(false);
                } else if (e instanceof RunEvent.StepFinished done && done.number() == 2) {
                    granted.set(true);
                }
            }).build();
            try (var app = AgentRuntime.builder().authorization(a ->
                    a.discovery() != revokeDiscovery || granted.get()).build()) {
                var result = app.run(spec, input);
                assertEquals("done", result.output());
                assertEquals(revokeDiscovery, model.calls().get(1).request().tools().isEmpty());
                assertEquals(1, model.calls().getLast().request().tools().size());
                assertTrue(model.calls().stream().flatMap(c -> c.request().messages().stream())
                        .noneMatch(message -> message.text().contains(BODY)));
                model.assertExhausted();
            }
        }
    }

    @Test
    void revocationDuringPreparationStopsTheAssembledRequestBeforeDispatch() {
        for (boolean discovery : List.of(true, false)) {
            for (boolean streaming : List.of(true, false)) {
                checkRevocation(discovery, streaming);
            }
        }
    }

    private static void checkRevocation(boolean discovery, boolean streaming) {
        var allowed = new AtomicBoolean(true);
        var sends = new AtomicInteger();
        var model = new ChatModel() {
            @Override public ModelConfig config() {
                return new ModelConfig("custom", ModelCapabilities.unknown(TOOLS, STREAMING, MULTIPLE_SYSTEM_MESSAGES));
            }

            @Override public ModelRequest prepare(ModelRequest input) {
                if (input.messages().getLast().equals(Message.system(BODY))) {
                    allowed.set(false);
                }
                return ChatModel.super.prepare(input);
            }

            @Override public ModelResponse generate(ModelRequest input) {
                return sends.incrementAndGet() == 1 ? MORE : ModelResponse.text("unexpected");
            }

            @Override public ModelResponse stream(ModelRequest input, Consumer<ModelDelta> listener) {
                return generate(input);
            }
        };
        var request = request();
        if (streaming) {
            request.onText(ignored -> {});
        }
        try (var app = AgentRuntime.builder().authorization(a -> a.discovery() != discovery || allowed.get()).build()) {
            var result = app.run(spec(model, Skill.of("brief", "description", BODY)), request.build());
            assertFalse(allowed.get());
            assertEquals(1, sends.get());
            assertEquals(RunStatus.FAILED, result.status());
            assertEquals(1, result.steps().size());
        }
    }

    @Test
    void authorizedBodiesStayOutOfTraceAndRecordingCallbacksUnderEveryRole() {
        for (boolean explicitUser : List.of(true, false)) {
            for (boolean multiple : List.of(true, false)) {
                for (boolean privateRun : List.of(true, false)) {
                    var store = new InMemoryTraceStore(1);
                    var fields = new ArrayList<String>();
                    var events = new ArrayList<RunEvent>();
                    var capabilities = multiple ? ModelCapabilities.unknown(TOOLS, PRIVATE_CONTEXT, MULTIPLE_SYSTEM_MESSAGES)
                            : ModelCapabilities.unknown(TOOLS, PRIVATE_CONTEXT);
                    var model = ScriptedChatModel.builder().config(new ModelConfig("test", capabilities))
                            .reply(MORE).reply(ModelResponse.text("done")).build();
                    var skill = Skill.of("brief", "description", BODY);
                    var spec = spec(model, explicitUser ? skill.asUserMessage() : skill);
                    var input = request().privateContext(privateRun).allowContentRecording(true)
                            .onEvent(events::add).build();
                    try (var app = AgentRuntime.builder().authorization(a -> true)
                            .telemetry(Telemetry.recording(store, (key, field, text) -> {
                                fields.add(text);
                                return text;
                            })).build()) {
                        var result = app.run(spec, input);
                        assertEquals(RunStatus.COMPLETED, result.status());
                        var second = model.calls().getLast().request().messages();
                        assertTrue(second.getLast().text().contains(BODY));
                        assertEquals(privateRun, fields.isEmpty());
                        var trace = store.find(SessionKey.of(spec, input), result.runId()).orElseThrow();
                        assertEquals((long) second.size(), trace.spans().getLast().attributes().get("messageCount"));
                        assertFalse((events.toString() + TraceCodec.encode(trace) + fields + skill).contains(BODY));
                        assertFalse(events.toString().contains("brief"));
                        assertFalse(events.toString().contains("private-id"));
                        assertTrue(result.steps().stream().flatMap(step -> step.toolResults().stream())
                                .noneMatch(action -> action.asMessage().text().contains(BODY)));
                    }
                }
            }
        }
    }

    @Test
    void overlappingUsersWithTheSameSessionNameAndCallIdCannotSeeEachOthersActivation() {
        var entered = new CountDownLatch(1);
        var bobDone = new CountDownLatch(1);
        var reads = new AtomicInteger();
        var model = new AbstractChatModel(new ModelConfig("custom",
                ModelCapabilities.unknown(TOOLS, MULTIPLE_SYSTEM_MESSAGES))) {
            @Override protected ModelResponse doGenerate(ModelRequest request) {
                var messages = request.messages();
                var user = messages.getFirst().text();
                if (messages.size() == 1) {
                    if ("bob".equals(user)) {
                        waitFor(entered);
                    }
                    return MORE;
                }
                if ("bob".equals(user)) {
                    bobDone.countDown();
                }
                return ModelResponse.text(messages.getLast().text());
            }
        };
        var spec = spec(model, Skill.of("brief", "description", () -> {
            reads.incrementAndGet();
            entered.countDown();
            waitFor(bobDone);
            return BODY;
        }));
        var first = new CopyOnWriteArrayList<RunEvent>();
        var second = new CopyOnWriteArrayList<RunEvent>();
        try (var app = AgentRuntime.builder().authorization(a -> a.discovery()
                || "alice".equals(a.context().identity().userId())).build()) {
            var alice = app.start(spec, request().input("alice").build(), first::add);
            var bob = app.start(spec, request().identity(new RunIdentity("org", "bob")).input("bob").build(), second::add);
            assertEquals(BODY, alice.await().output());
            assertEquals("TOOL_DENIED", bob.await().output());
            assertEquals(1, reads.get());
            assertTrue(first.contains(new RunEvent.SkillActivated(alice.runId(), 1, 1)));
            assertTrue(second.contains(new RunEvent.ToolDenied(bob.runId(), 1, 1, TOOL_DENIED)));
            assertTrue(second.stream().noneMatch(RunEvent.SkillActivated.class::isInstance));
        }
    }

    private record Empty() {}

    @Test
    void cancelledOrRevokedQueuedSkillCannotReadTheBody() {
        for (var reason : List.of("cancel", "hide", "execution")) {
            boolean cancel = reason.equals("cancel");
            var allowed = new AtomicBoolean(true);
            var reads = new AtomicInteger();
            var both = new CountDownLatch(2);
            var release = new CountDownLatch(1);
            var calls = List.of(new ToolCall("a", "work", "{}"), new ToolCall("b", "work", "{}"), CALL);
            var model = ScriptedChatModel.of(ModelResponse.tools(calls), ModelResponse.text("done"));
            var work = Tool.define("work", "work", Empty.class, String.class, (c, arg) -> {
                both.countDown();
                waitFor(release);
                return "ok";
            });
            var skill = Skill.of("brief", "brief", () -> BODY + reads.incrementAndGet());
            var spec = AgentSpec.builder().name("bot").model(model).tools(work).skills(skill).build();
            try (var app = AgentRuntime.builder().maxParallelTools(2).authorization(a ->
                    !"brief".equals(a.toolName()) || allowed.get()
                            || (a.discovery() && reason.equals("execution"))).build()) {
                var handle = app.start(spec, request().build(), ignored -> {});
                try {
                    waitFor(both);
                    if (cancel) {
                        assertTrue(handle.cancel());
                    } else {
                        allowed.set(false);
                    }
                } finally {
                    release.countDown();
                }
                var result = handle.await();
                assertEquals(0, reads.get());
                assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.COMPLETED, result.status());
                var last = result.steps().getFirst().toolResults().getLast();
                var code = reason.equals("hide") ? TOOL_NOT_AVAILABLE : TOOL_DENIED;
                assertEquals(cancel ? new ToolResult.Cancelled() : new ToolResult.Denied(code), last.result());
            }
        }
    }

    @Test
    void hidingTheSkillBeforeLoadingOrWhileLoadingPreventsDelivery() {
        for (boolean beforeRead : List.of(true, false)) {
            var visible = new AtomicBoolean(true);
            var reads = new AtomicInteger();
            var model = ScriptedChatModel.of(MORE, ModelResponse.text("done"));
            var skill = Skill.of("brief", "description", () -> {
                reads.incrementAndGet();
                visible.set(false);
                return BODY;
            });
            var events = new ArrayList<RunEvent>();
            var input = request().onEvent(event -> {
                events.add(event);
                if (beforeRead && event instanceof RunEvent.ModelFinished) {
                    visible.set(false);
                }
            }).build();
            try (var app = AgentRuntime.builder().authorization(a -> !a.discovery() || visible.get()).build()) {
                var result = app.run(spec(model, skill), input);
                assertEquals(beforeRead ? 0 : 1, reads.get());
                assertEquals(RunStatus.COMPLETED, result.status());
                var action = result.steps().getFirst().toolResults().getFirst();
                assertEquals(new ToolResult.Denied(TOOL_NOT_AVAILABLE), action.result());
                assertEquals(Message.toolResult(CALL.id(), TOOL_NOT_AVAILABLE.name()),
                        model.calls().getLast().request().messages().getLast());
                assertTrue(events.stream().noneMatch(RunEvent.SkillActivated.class::isInstance));
            }
        }
    }

    @Test
    void restoringAccessAfterAnEmptyDiscoverySnapshotCannotRestoreAnEarlierBody() {
        var visible = new AtomicBoolean(true);
        var model = ScriptedChatModel.of(MORE, ModelResponse.text("done"));
        var spec = spec(model, Skill.of("brief", "description", BODY));
        var input = request().onEvent(event -> {
            if (event instanceof RunEvent.SkillActivated) {
                visible.set(false);
            } else if (event instanceof RunEvent.ModelStarted start && start.number() == 2) {
                visible.set(true);
            }
        }).build();
        try (var app = AgentRuntime.builder().authorization(a -> !a.discovery() || visible.get()).build()) {
            var result = app.run(spec, input);
            assertEquals(RunStatus.COMPLETED, result.status());
            assertTrue(visible.get());
            var request = model.calls().getLast().request();
            assertTrue(request.tools().isEmpty());
            assertEquals(List.of(Message.user("go"), MORE.asMessage(),
                    Message.toolResult(CALL.id(), "Skill brief 已加载")), request.messages());
            model.assertExhausted();
        }
    }

    @Test
    void capabilityReadsCannotCarryRevokedInstructionsAcrossEitherModelBoundary() {
        for (boolean beforePrepare : List.of(true, false)) {
            for (boolean discovery : List.of(true, false)) {
                for (boolean streaming : List.of(true, false)) {
                    revokeWhileReadingModelCapabilities(beforePrepare, discovery, streaming);
                }
            }
        }
    }

    private static void revokeWhileReadingModelCapabilities(boolean beforePrepare, boolean discovery, boolean streaming) {
        var allowed = new AtomicBoolean(true);
        var activated = new AtomicBoolean();
        var reading = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var prepares = new AtomicInteger();
        var sends = new AtomicInteger();
        var model = new ChatModel() {
            @Override public ModelConfig config() {
                return new ModelConfig("custom", ModelCapabilities.unknown(TOOLS, STREAMING, MULTIPLE_SYSTEM_MESSAGES));
            }

            @Override public ModelCapabilities capabilities() {
                if (activated.get() && (beforePrepare || prepares.get() == 2)) {
                    reading.countDown();
                    waitFor(resume);
                }
                return config().capabilities();
            }

            @Override public ModelRequest prepare(ModelRequest input) {
                prepares.incrementAndGet();
                return input;
            }

            @Override public ModelResponse generate(ModelRequest input) {
                return sends.incrementAndGet() == 1 ? MORE : ModelResponse.text("unexpected");
            }

            @Override public ModelResponse stream(ModelRequest input, Consumer<ModelDelta> listener) {
                return generate(input);
            }
        };
        var input = request().onEvent(event -> {
            if (event instanceof RunEvent.SkillActivated) {
                activated.set(true);
            }
        });
        if (streaming) {
            input.onText(ignored -> {});
        }
        try (var app = AgentRuntime.builder().authorization(a -> a.discovery() != discovery || allowed.get()).build()) {
            var handle = app.start(spec(model, Skill.of("brief", "description", BODY)), input.build(), event -> {});
            try {
                waitFor(reading);
                allowed.set(false);
            } finally {
                resume.countDown();
            }
            var result = handle.await();
            assertEquals(1, sends.get());
            assertEquals(beforePrepare ? 1 : 2, prepares.get());
            assertEquals(RunFailure.MODEL_ERROR, result.failure().orElseThrow());
            assertEquals(1, result.steps().size());
        }
    }
}
