package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalInt;
import java.util.OptionalLong;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.function.UnaryOperator;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class TokenBudgetTest {
    private record Empty() {}

    private static final SessionKey HOME = new SessionKey(new RunIdentity("tenant", "user"), "bot", "home");
    private static final ModelCapabilities FULL = ModelCapabilities.of(100, 40, MEASURABLE_INPUT, PRIVATE_CONTEXT,
            STREAMING, IMAGES, TOOLS, MULTIPLE_SYSTEM_MESSAGES);
    private static final ModelConfig CONFIG = new ModelConfig("model", FULL);

    private static RunRequest.Builder input() {
        return RunRequest.builder().identity(HOME.identity()).sessionId(HOME.sessionId()).input("question");
    }

    private static AgentSpec.Builder agent(ChatModel model) {
        return AgentSpec.builder().name(HOME.agentId()).model(model);
    }

    private static AgentRuntime.Builder runtime(RequestTokenEstimator estimator) {
        return AgentRuntime.builder().tokenBudget(TokenBudget.reserveOutput(20, estimator));
    }

    private static final class Model implements ChatModel {
        ModelConfig config = CONFIG;
        ModelCapabilities advertised = FULL;
        UnaryOperator<ModelRequest> transform = UnaryOperator.identity();
        final List<ModelRequest> prepared = new ArrayList<>();
        final List<ModelRequest> sent = new ArrayList<>();

        @Override public ModelConfig config() {
            return config;
        }

        @Override public ModelCapabilities capabilities() {
            return advertised;
        }

        @Override public ModelRequest prepare(ModelRequest request) {
            prepared.add(request);
            return transform.apply(request);
        }

        @Override public ModelResponse generate(ModelRequest request) {
            sent.add(request);
            return ModelResponse.text("answer");
        }

        @Override public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> listener) {
            return generate(request);
        }
    }

    @Test
    void reservationAndRecordedLimitsRejectInvalidValues() {
        for (int invalid : List.of(Integer.MIN_VALUE, -1, 0)) {
            assertThrows(IllegalArgumentException.class, () -> TokenBudget.reserveOutput(invalid, (m, cfg, r, s) -> 1));
        }
        assertThrows(NullPointerException.class, () -> TokenBudget.reserveOutput(1, null));
        assertThrows(NullPointerException.class, () -> AgentRuntime.builder().tokenBudget(null));
        assertEquals(10, TokenBudget.reserveOutput(10, (m, cfg, r, s) -> 1).reservedOutputTokens());
        assertThrows(IllegalArgumentException.class, () -> new TokenEstimate(0, 1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new TokenEstimate(1, -1, 1, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new TokenEstimate(1, 1, Long.MAX_VALUE, 1, 1));
        assertThrows(IllegalArgumentException.class, () -> new TokenEstimate(1, 1, 10, 3, 4));
        assertThrows(IllegalArgumentException.class, () -> new TokenEstimate(1, 1, 10, 3, 0));
        assertFalse(new TokenEstimate(1, Long.MAX_VALUE, Long.MAX_VALUE - 1, 1, 1).fits());
    }

    @Test
    void exactLimitPreservesAuthorizedDeltasAndReportedUsage() {
        for (boolean stream : List.of(false, true)) {
            var expected = new ModelResponse("answer", "thought", List.of(), StopReason.STOP,
                    Optional.of(new TokenUsage(72, 5)));
            var model = ScriptedChatModel.builder().config(CONFIG).reply(expected).build();
            var events = new ArrayList<RunEvent>();
            var text = new StringBuilder();
            var thought = new StringBuilder();
            var request = input().notice("ui", "excluded".repeat(100)).onEvent(events::add);
            if (stream) {
                request.onText(text::append).onThinking(thought::append);
            }
            var estimates = new AtomicInteger();
            try (var app = runtime((active, settings, prepared, streaming) -> {
                estimates.incrementAndGet();
                assertSame(model, active);
                assertEquals(CONFIG, settings);
                assertEquals(stream, streaming);
                assertEquals(20, prepared.maxOutputTokens());
                assertFalse(prepared.privateContext());
                assertEquals(List.of(Message.user("question")), prepared.messages());
                assertThrows(UnsupportedOperationException.class, () -> prepared.messages().clear());
                assertThrows(UnsupportedOperationException.class, () -> prepared.tools().clear());
                assertTrue(events.stream().noneMatch(RunEvent.ModelStarted.class::isInstance));
                return 80;
            }).build()) {
                var result = app.run(agent(model).build(), request.build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals("answer", result.output());
                assertEquals(1, estimates.get());
                assertEquals(List.of(new TokenEstimate(1, 80, 80, 20, 20)), result.estimates());
                assertThrows(UnsupportedOperationException.class, () -> result.estimates().clear());
                assertEquals(expected.usage(), result.usage());
                assertEquals(stream ? "answer" : "", text.toString());
                assertEquals(stream ? "thought" : "", thought.toString());
                assertFalse((events.toString() + result).contains("thought"));
                assertEquals(20, model.calls().getFirst().request().maxOutputTokens());
                assertEquals(stream, model.calls().getFirst().streaming());
                model.assertExhausted();
            }
        }
    }

    @Test
    void oversizeBodyOrSchemaStopsBeforeModelEventsSpansAndHandlers() {
        for (boolean stream : List.of(false, true)) {
            for (boolean largeSchema : List.of(false, true)) {
                var model = new Model();
                var events = new ArrayList<RunEvent>();
                var traces = new InMemoryTraceStore(1);
                var handlers = new AtomicInteger();
                var longValue = "large".repeat(16);
                var tool = Tool.define("lookup", largeSchema ? longValue : "x", Empty.class, String.class, (ctx, in) -> {
                    handlers.incrementAndGet();
                    return "unexpected";
                });
                var request = input().input(largeSchema ? "x" : longValue).onEvent(events::add);
                if (stream) {
                    request.onText(ignored -> {});
                }
                try (var app = runtime((m, cfg, r, s) -> r.messages().getFirst().text().length()
                        + r.tools().getFirst().description().length())
                        .authorization(access -> true).telemetry(Telemetry.metadata(traces)).build()) {
                    var result = app.start(agent(model).tools(tool).build(), request.build(), e -> {}).await();
                    assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
                    assertTrue(result.failure().isEmpty());
                    assertEquals(List.of(new TokenEstimate(1, 81, 80, 20, 20)), result.estimates());
                    assertEquals(0, handlers.get());
                    assertTrue(model.sent.isEmpty());
                    assertTrue(result.steps().isEmpty());
                    assertEquals(List.of(new RunEvent.Started(result.runId()), new RunEvent.StepStarted(result.runId(), 1),
                            new RunEvent.Terminal(result.runId(), RunStatus.BUDGET_EXCEEDED, 0)), events);
                    assertEquals(1, traces.find(HOME, result.runId()).orElseThrow().spans().size());
                }
            }
        }
    }

    @Test
    void bothDeclarationsMustOptInAndPublishAReliableWindowBeforeAnyPrivateRead() {
        for (boolean configured : List.of(true, false)) {
            for (var failure : List.of(RunFailure.MODEL_INPUT_UNMEASURABLE, RunFailure.CONTEXT_WINDOW_UNAVAILABLE,
                    RunFailure.INVALID_TOKEN_BUDGET)) {
                var model = new Model();
                var restricted = switch (failure) {
                    case MODEL_INPUT_UNMEASURABLE -> ModelCapabilities.of(100, 40, PRIVATE_CONTEXT);
                    case CONTEXT_WINDOW_UNAVAILABLE -> ModelCapabilities.unknown(MEASURABLE_INPUT, PRIVATE_CONTEXT);
                    default -> ModelCapabilities.of(20, 10, MEASURABLE_INPUT, PRIVATE_CONTEXT);
                };
                if (configured) {
                    model.config = new ModelConfig("model", restricted);
                } else {
                    model.advertised = restricted;
                }
                var loads = new AtomicInteger();
                var estimates = new AtomicInteger();
                var traces = new InMemoryTraceStore(1);
                try (var app = runtime((m, cfg, r, s) -> estimates.incrementAndGet()).contextProvider(ctx -> {
                    loads.incrementAndGet();
                    return ContextSnapshot.empty();
                }).telemetry(Telemetry.metadata(traces)).build()) {
                    var result = app.run(agent(model).build(), input().build());
                    assertEquals(Optional.of(failure), result.failure());
                    assertEquals(restricted.contextWindow(), result.contextWindow());
                    assertEquals(result.contextWindow(), traces.find(HOME, result.runId()).orElseThrow().contextWindow());
                    assertTrue(result.estimates().isEmpty());
                    assertEquals(0, loads.get());
                    assertEquals(0, estimates.get());
                    assertTrue(model.prepared.isEmpty());
                    assertTrue(model.sent.isEmpty());
                }
            }
        }
    }

    @Test
    void invalidEstimatesAreSafeAndLongMaxValueIsAnOverrunWithoutArithmeticOverflow() {
        for (var estimator : List.<RequestTokenEstimator>of((m, cfg, r, s) -> -1,
                (m, cfg, r, s) -> Math.addExact(Long.MAX_VALUE, 1),
                (m, cfg, r, s) -> { throw new IllegalStateException("private-error"); },
                (m, cfg, r, s) -> { throw new AssertionError("private-assertion"); },
                (m, cfg, r, s) -> { throw new CancellationException("private-dependency"); })) {
            var model = new Model();
            var errors = new ArrayList<RuntimeException>();
            try (var app = runtime(estimator).diagnostics((id, error) -> errors.add(error)).build()) {
                var result = app.run(agent(model).build(), input().build());
                assertEquals(Optional.of(RunFailure.TOKEN_ESTIMATE_FAILED), result.failure());
                assertTrue(result.estimates().isEmpty());
                assertTrue(errors.isEmpty());
                assertTrue(model.sent.isEmpty());
                assertFalse(result.toString().contains("private-"));
            }
        }
        var model = new Model();
        model.advertised = new ModelCapabilities(OptionalLong.of(Long.MAX_VALUE), OptionalInt.empty(),
                Set.of(MEASURABLE_INPUT));
        model.config = new ModelConfig("large", model.advertised);
        try (var app = runtime((m, cfg, r, s) -> Long.MAX_VALUE).build()) {
            var result = app.run(agent(model).build(), input().build());
            assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
            assertEquals(List.of(new TokenEstimate(1, Long.MAX_VALUE, Long.MAX_VALUE - 20, 20, 20)), result.estimates());
            assertTrue(model.sent.isEmpty());
        }
    }

    @Test
    void usesMinimumWindowAndCapWithoutReducingTheAmountReservedForOutput() {
        for (boolean configured : List.of(true, false)) {
            for (int defaultLimit : List.of(0, 5, 24)) {
                var model = new Model();
                var small = ModelCapabilities.of(75, 12, MEASURABLE_INPUT);
                var large = ModelCapabilities.of(100, 30, MEASURABLE_INPUT);
                Integer existing = defaultLimit == 0 ? null : (configured ? Math.min(12, defaultLimit) : defaultLimit);
                model.config = new ModelConfig("model", configured ? small : large, 0.0, existing, 0.9);
                model.advertised = configured ? large : small;
                int expectedCap = existing == null ? 12 : Math.min(12, existing);
                var count = new AtomicInteger(55);
                try (var app = runtime((m, cfg, r, s) -> count.getAndIncrement()).build()) {
                    var spec = agent(model).build();
                    var first = app.run(spec, input().build());
                    assertEquals(RunStatus.COMPLETED, first.status());
                    assertEquals(OptionalLong.of(75), first.contextWindow());
                    assertEquals(List.of(new TokenEstimate(1, 55, 55, 20, expectedCap)), first.estimates());
                    assertEquals(RunStatus.BUDGET_EXCEEDED, app.run(spec, input().build()).status());
                    assertEquals(1, model.sent.size());
                    assertEquals(expectedCap, model.sent.getFirst().maxOutputTokens());
                    assertEquals(0.0, model.sent.getFirst().temperature());
                    assertEquals(0.9, model.sent.getFirst().topP());
                    assertEquals(existing, model.config.maxOutputTokens());
                }
            }
        }
    }

    @Test
    void normalizesBeforeEstimatingAndDispatchesTheSamePreparedInput() {
        for (boolean canMeasureImage : List.of(true, false)) {
            var model = new Model();
            var image = Message.user(ImagePart.of("image/png", new byte[]{1, 2, 3}));
            model.transform = r -> r.toBuilder().messages(List.of(image)).build();
            var seen = new ArrayList<ModelRequest>();
            try (var app = runtime((m, cfg, r, s) -> {
                seen.add(r);
                if (!canMeasureImage) {
                    throw new IllegalArgumentException("No image estimate");
                }
                return 77;
            }).build()) {
                var result = app.run(agent(model).build(), input().build());
                assertEquals(List.of(Message.user("question")), model.prepared.getFirst().messages());
                assertEquals(1, seen.size());
                assertEquals(List.of(image), seen.getFirst().messages());
                if (canMeasureImage) {
                    assertEquals(RunStatus.COMPLETED, result.status());
                    assertSame(seen.getFirst(), model.sent.getFirst());
                } else {
                    assertEquals(Optional.of(RunFailure.TOKEN_ESTIMATE_FAILED), result.failure());
                    assertTrue(model.sent.isEmpty());
                }
            }
        }
    }

    @Test
    void adapterCannotChangeThePerCallCapOrSwitchModelsDuringPreparation() {
        for (var change : List.of("remove", "increase", "decrease", "switch")) {
            var model = new Model();
            var estimates = new AtomicInteger();
            model.transform = r -> switch (change) {
                case "remove" -> r.toBuilder().maxOutputTokens(null).build();
                case "increase" -> r.toBuilder().maxOutputTokens(21).build();
                case "decrease" -> r.toBuilder().maxOutputTokens(19).build();
                default -> {
                    model.config = new ModelConfig("other", FULL);
                    yield r;
                }
            };
            try (var app = runtime((m, cfg, r, s) -> estimates.incrementAndGet()).build()) {
                var result = app.run(agent(model).build(), input().build());
                assertEquals(Optional.of(RunFailure.MODEL_INPUT_UNMEASURABLE), result.failure());
                assertEquals(0, estimates.get());
                assertTrue(model.sent.isEmpty());
            }
        }
    }

    @Test
    void changesDuringEstimationOrStartInvalidateTheGrantAndTheMeasurement() {
        for (boolean atStart : List.of(false, true)) {
            for (var change : List.of("model", "window", "capability", "tool", "cancel")) {
                invalidate(atStart, change);
            }
        }
    }

    private static void invalidate(boolean atStart, String change) {
        var model = new Model();
        var allowed = new AtomicBoolean(true);
        var cancelled = new AtomicBoolean();
        var seen = new AtomicInteger();
        var events = new ArrayList<RunEvent>();
        var tool = Tool.define("read", "read", Empty.class, String.class, (ctx, args) -> "unexpected");
        Runnable update = () -> {
            switch (change) {
                case "model" -> model.config = new ModelConfig("other", FULL);
                case "window" -> model.advertised = ModelCapabilities.of(60, 40, MEASURABLE_INPUT, TOOLS);
                case "capability" -> model.advertised = ModelCapabilities.of(100, 40, TOOLS);
                case "tool" -> allowed.set(false);
                case "cancel" -> cancelled.set(true);
                default -> throw new AssertionError();
            }
        };
        var request = input().cancellation(cancelled::get).onEvent(event -> {
            events.add(event);
            if (atStart && event instanceof RunEvent.ModelStarted) {
                update.run();
            }
        });
        try (var app = runtime((active, settings, r, streaming) -> {
            seen.incrementAndGet();
            assertEquals(1, r.tools().size());
            if (!atStart) {
                update.run();
            }
            return 80;
        }).authorization(access -> allowed.get()).build()) {
            var result = app.run(agent(model).tools(tool).build(), request.build());
            assertTrue(model.sent.isEmpty(), change);
            assertEquals(1, seen.get());
            assertEquals(atStart ? 1 : 0, events.stream().filter(RunEvent.ModelStarted.class::isInstance).count());
            assertEquals(atStart ? 1 : 0, events.stream().filter(RunEvent.ModelFailed.class::isInstance).count());
            assertEquals(change.equals("cancel") ? RunStatus.CANCELLED : RunStatus.FAILED, result.status());
            assertEquals(new RunEvent.Terminal(result.runId(), result.status(), 0), events.getLast());
        }
    }

    @Test
    void zeroCallsAndPreCancelledRunsNeedNoEstimatorOrWindow() {
        var model = new Model();
        model.advertised = ModelCapabilities.unknown();
        var seen = new AtomicInteger();
        try (var app = runtime((m, cfg, r, s) -> seen.incrementAndGet()).build()) {
            var spec = agent(model).build();
            assertEquals(RunStatus.BUDGET_EXCEEDED, app.run(spec, input().modelCallBudget(0).build()).status());
            assertEquals(RunStatus.CANCELLED, app.run(spec, input().cancellation(() -> true).build()).status());
            assertEquals(0, seen.get());
            assertTrue(model.prepared.isEmpty());
            assertTrue(model.sent.isEmpty());
        }
    }

    @Test
    void toolRemovalAffectsTheNextEstimateWithoutErasingTheCompletedPair() {
        var granted = new AtomicBoolean(true);
        var handlers = new AtomicInteger();
        var tool = Tool.define("lookup", "visible".repeat(150), Empty.class, String.class, (host, input) -> {
            handlers.incrementAndGet();
            granted.set(false);
            return "old result";
        });
        var hidden = Tool.define("forbidden", "secret".repeat(150), Empty.class, String.class, (h, i) -> "unexpected");
        var call = ModelResponse.tools(List.of(new ToolCall("pair", "lookup", "{}")));
        var model = ScriptedChatModel.builder().config(CONFIG).reply(call).reply(ModelResponse.text("done")).build();
        var requests = new ArrayList<ModelRequest>();
        try (var app = runtime((m, cfg, r, s) -> {
            requests.add(r);
            return r.tools().size() + 1;
        }).authorization(access -> access.toolName().equals("lookup") && granted.get()).build()) {
            var result = app.run(agent(model).tools(tool, hidden).build(), input().build());
            assertEquals("done", result.output());
            assertEquals(1, handlers.get());
            assertEquals(2, requests.size());
            assertEquals(List.of(tool.schema()), requests.getFirst().tools());
            assertTrue(requests.getLast().tools().isEmpty());
            assertEquals(List.of(Message.user("question"), call.asMessage(), Message.toolResult("pair", "old result")),
                    requests.getLast().messages());
            assertEquals(requests, model.calls().stream().map(ScriptedChatModel.Call::request).toList());
            assertEquals(List.of(2L, 1L), result.estimates().stream().map(TokenEstimate::inputTokens).toList());
            model.assertExhausted();
        }
    }

    @Test
    void everyVisibleSourceContributesToTheFollowingRoundButNeverToCommittedHistoryOnOverrun() {
        for (String source : List.of("skill", "steer", "grace", "reference", "history")) {
            var store = new InMemorySessionStore();
            var history = List.of(Message.user("earlier"), Message.assistant("earlier answer"));
            store.append(HOME, 0, history);
            var initial = new ModelResponse("partial", "", List.of(new ToolCall("a", "brief", "{}")),
                    StopReason.TOOL_CALLS, Optional.of(new TokenUsage(12, 3)));
            var script = ScriptedChatModel.builder().config(CONFIG);
            boolean immediate = source.equals("reference") || source.equals("history");
            if (!immediate) {
                script.reply(initial);
            }
            var model = script.build();
            var seen = new ArrayList<ModelRequest>();
            var tasks = new ArrayDeque<Runnable>();
            var handles = new ArrayList<RunHandle>();
            var spec = agent(model).instructions("static").skills(Skill.of("brief", "brief", "trusted-skill"))
                    .maxSteps(1).graceTurns(1).build();
            var marker = switch (source) {
                case "skill" -> "trusted-skill";
                case "steer" -> "follow up";
                case "grace" -> "请立即收尾";
                case "reference" -> "private-reference";
                default -> "earlier answer";
            };
            try (var app = runtime((m, cfg, r, s) -> {
                seen.add(r);
                return r.messages().stream().anyMatch(msg -> msg.text().contains(marker)) ? 81 : 1;
            }).authorization(access -> true).sessionStore(store).executor(tasks::add)
                    .contextProvider(ctx -> ContextSnapshot.of("platform", List.of("private-reference"))).build()) {
                var handle = app.start(spec, input().notice("ui", "invisible").build(), event -> {
                    if (event instanceof RunEvent.StepFinished done && done.number() == 1) {
                        handles.getFirst().steer("follow up");
                    }
                });
                handles.add(handle);
                tasks.remove().run();
                var result = handle.await();
                assertEquals(RunStatus.BUDGET_EXCEEDED, result.status(), source);
                assertEquals(immediate ? 1 : 2, seen.size());
                assertEquals(seen.size(), result.estimates().size());
                assertEquals(immediate ? 0 : 1, model.callCount());
                assertEquals(immediate ? Optional.empty() : initial.usage(), result.usage());
                assertEquals(immediate ? "" : "partial", result.output());
                assertTrue(seen.stream().allMatch(ModelRequest::privateContext));
                assertEquals(new TokenEstimate(seen.size(), 81, 80, 20, 20), result.estimates().getLast());
                var messages = seen.getLast().messages();
                assertTrue(messages.stream().noneMatch(m -> m.text().contains("invisible")));
                if (!immediate) {
                    assertEquals(List.of(initial.asMessage(), Message.toolResult("a", "Skill brief 已加载"),
                            Message.system("trusted-skill"), Message.user("follow up"),
                            Message.user("已达轮数上限，请立即收尾输出最终结果。")),
                            messages.subList(messages.size() - 5, messages.size()));
                }
                assertEquals(new Session(HOME, 1, new Transcript(history)), store.load(HOME));
                model.assertExhausted();
            }
        }
    }

    @Test
    void estimatorCannotDispatchAnAlreadyRevokedSkillEvenWhenDiscoveryRemainsAllowed() {
        var model = ScriptedChatModel.builder().config(CONFIG)
                .reply(ModelResponse.tools(List.of(new ToolCall("id", "brief", "{}")))).build();
        var allowed = new AtomicBoolean(true);
        var estimates = new AtomicInteger();
        var skill = Skill.of("brief", "brief", "trusted-skill");
        try (var app = runtime((m, cfg, r, s) -> {
            if (estimates.incrementAndGet() == 2) {
                assertEquals(Message.system("trusted-skill"), r.messages().getLast());
                allowed.set(false);
            }
            return 1;
        }).authorization(access -> access.discovery() || allowed.get()).build()) {
            var result = app.run(agent(model).skills(skill).build(), input().build());
            assertEquals(Optional.of(RunFailure.MODEL_ERROR), result.failure());
            assertEquals(2, estimates.get());
            assertFalse(allowed.get());
            assertEquals(1, result.steps().size());
            model.assertExhausted();
        }
    }

    @Test
    void aRealCancellationDuringAFailingEstimateWinsOverTheEstimatorError() {
        var model = new Model();
        var cancelled = new AtomicBoolean();
        try (var app = runtime((active, settings, request, streaming) -> {
            cancelled.set(true);
            throw new IllegalStateException("private-diagnostic");
        }).build()) {
            var result = app.run(agent(model).build(), input().cancellation(cancelled::get).build());
            assertTrue(cancelled.get());
            assertEquals(RunStatus.CANCELLED, result.status());
            assertTrue(result.estimates().isEmpty());
            assertTrue(model.sent.isEmpty());
        }
    }

    @Test
    void aRunKeepsItsCompletedStepWhenTheSecondWindowBecomesUnknown() {
        var ready = new AtomicBoolean(true);
        var calls = new AtomicInteger();
        var first = new ModelResponse("partial", "", List.of(new ToolCall("id", "read", "{}")),
                StopReason.TOOL_CALLS, Optional.of(new TokenUsage(50, 10)));
        var model = new ChatModel() {
            @Override public ModelConfig config() {
                return CONFIG;
            }

            @Override public ModelCapabilities capabilities() {
                return ready.get() ? FULL : ModelCapabilities.unknown(MEASURABLE_INPUT, TOOLS);
            }

            @Override public ModelResponse generate(ModelRequest request) {
                calls.incrementAndGet();
                return first;
            }

            @Override public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> listener) {
                return generate(request);
            }
        };
        var read = Tool.define("read", "read", Empty.class, String.class, (host, args) -> {
            ready.set(false);
            return "done";
        });
        var estimates = new AtomicInteger();
        try (var app = runtime((m, cfg, r, s) -> estimates.incrementAndGet()).authorization(access -> true).build()) {
            var result = app.run(agent(model).tools(read).build(), input().build());
            assertEquals(Optional.of(RunFailure.CONTEXT_WINDOW_UNAVAILABLE), result.failure());
            assertTrue(result.contextWindow().isEmpty());
            assertEquals(first.usage(), result.usage());
            assertEquals("partial", result.output());
            assertEquals(1, calls.get());
            assertEquals(1, result.steps().size());
            assertEquals(1, estimates.get());
            assertEquals(List.of(new TokenEstimate(1, 1, 80, 20, 20)), result.estimates());
        }
    }
}
