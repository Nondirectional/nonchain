package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class TokenBudgetGateTest {
    private enum Gate { PREPARE, ESTIMATE, START, DISPATCH }

    private record Empty() {}

    private static final SessionKey HOME = new SessionKey(new RunIdentity("tenant", "user"), "bot", "home");
    private static final ModelCapabilities FULL = ModelCapabilities.of(100, 40, MEASURABLE_INPUT, PRIVATE_CONTEXT,
            STREAMING, TOOLS);

    private static RunRequest.Builder input() {
        return RunRequest.builder().identity(HOME.identity()).sessionId(HOME.sessionId()).input("question");
    }

    private static final class Model implements ChatModel {
        ModelCapabilities configured = FULL;
        ModelCapabilities published = FULL;
        final AtomicReference<Gate> stage = new AtomicReference<>();
        final AtomicBoolean checked = new AtomicBoolean();
        Gate target;
        Consumer<Gate> onRead = ignored -> {};
        boolean activateSkill;
        int prepares;
        int sends;

        @Override public ModelConfig config() {
            return new ModelConfig("test", configured);
        }

        @Override public ModelCapabilities capabilities() {
            onRead.accept(stage.get());
            if (target != null && target == stage.get()) {
                checked.set(true);
            }
            return published;
        }

        @Override public ModelRequest prepare(ModelRequest request) {
            prepares++;
            stage.set(Gate.ESTIMATE);
            return request;
        }

        @Override public ModelResponse generate(ModelRequest request) {
            sends++;
            if (activateSkill && sends == 1) {
                return ModelResponse.tools(List.of(new ToolCall("id", "brief", "{}")));
            }
            return ModelResponse.text("answer");
        }

        @Override public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> listener) {
            return generate(request);
        }

        void narrow(boolean changeConfig, ModelCapabilities restricted) {
            if (changeConfig) {
                configured = restricted;
            } else {
                published = restricted;
            }
        }
    }

    @Test
    void aPolicyLookupCannotAuthorizeAHandoffUnderObsoleteModelLimits() throws InterruptedException {
        for (var gate : Gate.values()) {
            for (boolean stream : List.of(false, true)) {
                for (boolean changeConfig : List.of(false, true)) {
                    narrowWhileChecking(gate, stream, changeConfig);
                }
            }
        }
    }

    private static void narrowWhileChecking(Gate gate, boolean stream, boolean changeConfig) throws InterruptedException {
        var model = new Model();
        model.target = gate;
        var reading = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var estimates = new AtomicInteger();
        var starts = new AtomicInteger();
        var tool = Tool.define("read", "read", Empty.class, String.class, (ctx, args) -> "unexpected");
        var spec = AgentSpec.builder().name(HOME.agentId()).model(model).tools(tool).build();
        var request = input().onEvent(event -> {
            if (event instanceof RunEvent.StepStarted) {
                model.stage.set(Gate.PREPARE);
            } else if (event instanceof RunEvent.ModelStarted) {
                starts.incrementAndGet();
                model.stage.set(Gate.DISPATCH);
            }
        });
        if (stream) {
            request.onText(ignored -> {});
        }
        var budget = TokenBudget.reserveOutput(20, (active, settings, prepared, streaming) -> {
            estimates.incrementAndGet();
            model.stage.set(Gate.START);
            return 80;
        });
        try (var app = AgentRuntime.builder().tokenBudget(budget)
                .contextProvider(ctx -> ContextSnapshot.of("", List.of("private")))
                .authorization(access -> {
                    if (access.discovery() && model.checked.get()) {
                        reading.countDown();
                        try {
                            return resume.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    }
                    return true;
                }).build()) {
            var handle = app.start(spec, request.build(), event -> {});
            try {
                assertTrue(reading.await(5, TimeUnit.SECONDS), gate.name());
                model.narrow(changeConfig, gate == Gate.PREPARE
                        ? ModelCapabilities.of(100, 40, MEASURABLE_INPUT, STREAMING, TOOLS)
                        : ModelCapabilities.of(60, 40, MEASURABLE_INPUT, PRIVATE_CONTEXT, STREAMING, TOOLS));
            } finally {
                resume.countDown();
            }
            var result = handle.await();
            assertEquals(gate == Gate.PREPARE ? 0 : 1, model.prepares, gate.name());
            assertEquals(gate == Gate.PREPARE || gate == Gate.ESTIMATE ? 0 : 1, estimates.get(), gate.name());
            assertEquals(gate == Gate.DISPATCH ? 1 : 0, starts.get(), gate.name());
            assertEquals(0, model.sends, gate.name());
            assertEquals(Optional.of(RunFailure.MODEL_INPUT_UNMEASURABLE), result.failure(), gate.name());
            assertTrue(result.steps().isEmpty());
        }
    }

    private static Stream<Arguments> skillRevocationCases() {
        // START and DISPATCH are separate gates only when measured preflight is enabled.
        return Stream.of(Gate.values()).flatMap(gate -> Stream.of(false, true)
                .filter(measured -> measured || gate == Gate.PREPARE || gate == Gate.ESTIMATE)
                .flatMap(measured -> Stream.of(false, true).flatMap(stream -> Stream.of(false, true)
                        .map(discovery -> Arguments.of(gate, measured, stream, discovery)))));
    }

    @ParameterizedTest(name = "{0}, measured={1}, stream={2}, discovery={3}")
    @MethodSource("skillRevocationCases")
    void theLastModelReadCannotHandOffARevokedSkill(Gate gate, boolean measured, boolean stream, boolean discovery)
            throws InterruptedException {
        var reading = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var reads = new AtomicInteger();
        var allowed = new AtomicBoolean(true);
        var starts = new AtomicInteger();
        var estimates = new AtomicInteger();
        var model = new Model();
        model.activateSkill = true;
        model.onRead = phase -> {
            if (model.sends == 1 && phase == gate && reads.incrementAndGet() == 2) {
                reading.countDown();
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("Timed out waiting for revocation");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
        };
        var spec = AgentSpec.builder().name(HOME.agentId()).model(model)
                .skills(Skill.of("brief", "brief", "trusted")).build();
        var request = input().onEvent(event -> {
            if (event instanceof RunEvent.StepStarted step && step.number() == 2) {
                model.stage.set(Gate.PREPARE);
            } else if (event instanceof RunEvent.ModelStarted && measured) {
                starts.incrementAndGet();
                model.stage.set(Gate.DISPATCH);
            }
        });
        if (stream) {
            request.onText(ignored -> {});
        }
        var builder = AgentRuntime.builder().authorization(a -> a.discovery() != discovery || allowed.get());
        if (measured) {
            builder.tokenBudget(TokenBudget.reserveOutput(20, (m, c, r, s) -> {
                estimates.incrementAndGet();
                model.stage.set(Gate.START);
                return 1;
            }));
        }
        try (var app = builder.build()) {
            var handle = app.start(spec, request.build(), event -> {});
            try {
                assertTrue(reading.await(5, TimeUnit.SECONDS), gate.name());
                allowed.set(false);
            } finally {
                resume.countDown();
            }
            var result = handle.await();
            int expectedEstimates = measured ? switch (gate) {
                case PREPARE, ESTIMATE -> 1;
                case START, DISPATCH -> 2;
            } : 0;
            int expectedStarts = measured ? (gate == Gate.DISPATCH ? 2 : 1) : 0;
            assertAll(
                    () -> assertEquals(Optional.of(RunFailure.MODEL_ERROR), result.failure()),
                    () -> assertEquals(1, result.steps().size(), "completed steps"),
                    () -> assertEquals(1, model.sends, "model sends"),
                    () -> assertEquals(gate == Gate.PREPARE ? 1 : 2, model.prepares, "model prepares"),
                    () -> assertEquals(expectedEstimates, estimates.get(), "budget estimates"),
                    () -> assertEquals(expectedStarts, starts.get(), "model start events"));
        }
    }

    @Test
    void evenAnEarlyExitReportsOnlyTheCommonWindowWithoutValidatingTheReservation() {
        var loads = new AtomicInteger();
        var store = new SessionStore() {
            @Override public Session load(SessionKey key) {
                loads.incrementAndGet();
                throw new IllegalStateException("offline");
            }

            @Override public long append(SessionKey key, long expectedVersion, List<Message> entries) {
                throw new AssertionError();
            }
        };
        var estimates = new AtomicInteger();
        var traces = new InMemoryTraceStore(1);
        var budget = TokenBudget.reserveOutput(20, (m, c, r, s) -> estimates.incrementAndGet());
        try (var app = AgentRuntime.builder().sessionStore(store).tokenBudget(budget)
                .telemetry(Telemetry.metadata(traces)).build()) {
            for (boolean changeConfig : List.of(true, false)) {
                for (var restricted : List.of(ModelCapabilities.unknown(), ModelCapabilities.of(20, 10))) {
                    var model = new Model();
                    model.narrow(changeConfig, restricted);
                    var spec = AgentSpec.builder().name(HOME.agentId()).model(model).build();
                    for (int quota : List.of(0, 1)) {
                        var result = app.run(spec, input().modelCallBudget(quota).build());
                        assertEquals(quota == 0 ? RunStatus.BUDGET_EXCEEDED : RunStatus.FAILED, result.status());
                        assertEquals(quota == 0 ? Optional.empty() : Optional.of(RunFailure.SESSION_LOAD_ERROR),
                                result.failure());
                        assertEquals(restricted.contextWindow(), result.contextWindow());
                        assertEquals(result.contextWindow(), traces.find(HOME, result.runId()).orElseThrow().contextWindow());
                        assertEquals(0, model.prepares);
                        assertEquals(0, model.sends);
                    }
                }
            }
        }
        assertEquals(4, loads.get());
        assertEquals(0, estimates.get());
    }

    @Test
    void unmeasuredSkillCallsAcceptWiderWindowsButStillRequirePrivateSupport() throws InterruptedException {
        for (boolean stream : List.of(false, true)) {
            for (boolean withdraw : List.of(false, true)) {
                for (int check : List.of(2, 4, 5)) {
                    // After activation, 1 retains the Skill. Checks 2/3 and 5/6 bracket the final model reads.
                    changeDuringSkillAuthorization(stream, withdraw, check);
                }
            }
        }
    }

    private static void changeDuringSkillAuthorization(boolean stream, boolean withdraw, int check)
            throws InterruptedException {
        var model = new Model();
        model.activateSkill = true;
        var active = new AtomicBoolean();
        var reads = new AtomicInteger();
        var ready = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        var spec = AgentSpec.builder().name(HOME.agentId()).model(model)
                .skills(Skill.of("brief", "brief", "trusted")).build();
        var request = input().onEvent(event -> {
            if (event instanceof RunEvent.SkillActivated) {
                active.set(true);
            }
        });
        if (stream) {
            request.onText(ignored -> {});
        }
        try (var app = AgentRuntime.builder().contextProvider(ctx -> ContextSnapshot.of("", List.of("private")))
                .authorization(access -> {
                    if (active.get() && !access.discovery() && reads.incrementAndGet() == check) {
                        ready.countDown();
                        try {
                            return resume.await(10, TimeUnit.SECONDS);
                        } catch (InterruptedException interrupted) {
                            Thread.currentThread().interrupt();
                            return false;
                        }
                    }
                    return true;
                }).build()) {
            var handle = app.start(spec, request.build(), event -> {});
            try {
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                model.published = withdraw ? ModelCapabilities.of(200, 40, MEASURABLE_INPUT, STREAMING, TOOLS)
                        : ModelCapabilities.of(200, 40, MEASURABLE_INPUT, PRIVATE_CONTEXT, STREAMING, TOOLS);
            } finally {
                resume.countDown();
            }
            var result = handle.await();
            assertTrue(result.estimates().isEmpty());
            assertEquals(withdraw ? RunStatus.FAILED : RunStatus.COMPLETED, result.status());
            assertEquals(withdraw && check == 2 ? 1 : 2, model.prepares);
            assertEquals(withdraw ? 1 : 2, model.sends);
            assertEquals(200, result.contextWindow().orElseThrow());
        }
    }
}
