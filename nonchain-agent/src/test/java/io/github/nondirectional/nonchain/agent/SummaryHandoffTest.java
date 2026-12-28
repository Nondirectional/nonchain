package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.Arguments;
import org.junit.jupiter.params.provider.MethodSource;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;
import java.util.stream.Stream;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class SummaryHandoffTest {
    private enum Phase { PREPARE, ESTIMATE, GENERATE }
    private record Empty() {}
    private static final ModelCapabilities FULL = ModelCapabilities.of(100, 40, MEASURABLE_INPUT,
            PRIVATE_CONTEXT, STREAMING, TOOLS);
    private static final SessionKey KEY = new SessionKey(new RunIdentity("tenant", "user"), "reader", "home");

    private static final class Model implements ChatModel {
        private volatile ModelCapabilities configured = FULL;
        private volatile ModelCapabilities published = FULL;
        private Runnable onRead = () -> {};
        private int prepares;
        private int estimates;
        private int sends;
        private int reads;

        @Override public ModelConfig config() {
            return new ModelConfig("model", configured);
        }

        @Override public ModelCapabilities capabilities() {
            reads++;
            onRead.run();
            return published;
        }

        @Override public ModelRequest prepare(ModelRequest request) {
            prepares++;
            return request;
        }

        @Override public ModelResponse generate(ModelRequest request) {
            sends++;
            return ModelResponse.text("answer");
        }

        @Override public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> listener) {
            return generate(request);
        }

        boolean aboutTo(Phase phase) {
            // The first capabilities read binds the original summary limits.
            return switch (phase) {
                case PREPARE -> reads > 1 && prepares == 0;
                case ESTIMATE -> prepares == 1 && estimates == 0;
                case GENERATE -> estimates == 1 && sends == 0;
            };
        }
    }

    private static AgentRuntime.Builder runtime(Model primary, Model summary) {
        var store = new InMemorySessionStore();
        store.append(KEY, 0, List.of(Message.user("old"), Message.assistant("closed")));
        var budget = TokenBudget.reserveOutput(20, (active, config, request, stream) -> {
            if (active == primary) {
                return request.messages().contains(Message.user("old")) ? 81 : 10;
            }
            summary.estimates++;
            return 80;
        });
        return AgentRuntime.builder().sessionStore(store).tokenBudget(budget)
                .contextCompactor(ContextCompactor.incremental(summary).keepRecentTurns(0));
    }

    private static Stream<Arguments> summaryNarrowingCases() {
        return Stream.of(Phase.values()).flatMap(phase -> Stream.of(true, false).flatMap(stream ->
                Stream.of(true, false).flatMap(config -> Stream.of(true, false)
                        .map(privacy -> Arguments.of(phase, stream, config, privacy)))));
    }

    @ParameterizedTest(name = "{0}, stream={1}, config={2}, revoke private support={3}")
    @MethodSource("summaryNarrowingCases")
    void aBlockedPrimaryReadCannotPassAnObsoleteWindowOrPrivateGrantToTheSummaryModel(
            Phase phase, boolean stream, boolean config, boolean privacy)
            throws InterruptedException {
        var primary = new Model();
        var summary = new Model();
        var observed = new AtomicBoolean();
        var waiting = new CountDownLatch(1);
        var resume = new CountDownLatch(1);
        summary.onRead = () -> observed.set(summary.aboutTo(phase));
        primary.onRead = () -> {
            if (observed.get()) {
                waiting.countDown();
                try {
                    if (!resume.await(10, TimeUnit.SECONDS)) {
                        throw new AssertionError("Timed out waiting for the model change");
                    }
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(interrupted);
                }
            }
        };
        var terminal = new AtomicInteger();
        var spec = AgentSpec.builder().name(KEY.agentId()).model(primary).build();
        var request = RunRequest.builder().identity(KEY.identity()).sessionId(KEY.sessionId()).input("question");
        if (stream) {
            request.onText(ignored -> {});
        }
        try (var app = runtime(primary, summary).build()) {
            var handle = app.start(spec, request.build(), event -> {
                if (event instanceof RunEvent.Terminal) {
                    terminal.incrementAndGet();
                }
            });
            try {
                assertTrue(waiting.await(5, TimeUnit.SECONDS), phase.name());
                var narrowed = privacy ? ModelCapabilities.of(100, 40, MEASURABLE_INPUT)
                        : ModelCapabilities.of(80, 40, MEASURABLE_INPUT, PRIVATE_CONTEXT);
                if (config) {
                    summary.configured = narrowed;
                } else {
                    summary.published = narrowed;
                }
            } finally {
                resume.countDown();
            }
            var result = handle.await();
            assertAll(
                    () -> assertEquals(RunStatus.BUDGET_EXCEEDED, result.status()),
                    () -> assertEquals(1, terminal.get(), "terminal events"),
                    () -> assertEquals(0, primary.sends, "primary sends"),
                    () -> assertEquals(0, summary.sends, "summary sends"),
                    () -> assertEquals(phase == Phase.PREPARE ? 0 : 1, summary.prepares, "summary prepares"),
                    () -> assertEquals(phase == Phase.GENERATE ? 1 : 0, summary.estimates, "summary estimates"));
        }
    }

    @Test
    void evenTheFinalSummaryModelReadCanRevokeTheOriginalToolGrant() {
        for (var phase : Phase.values()) {
            var primary = new Model();
            var summary = new Model();
            var allowed = new AtomicBoolean(true);
            var reads = new AtomicInteger();
            summary.onRead = () -> {
                if (summary.aboutTo(phase) && reads.incrementAndGet() == 2) {
                    allowed.set(false);
                }
            };
            var tool = Tool.define("read", "read", Empty.class, String.class, (ctx, args) -> "unused");
            var spec = AgentSpec.builder().name(KEY.agentId()).model(primary).tools(tool).build();
            var request = RunRequest.builder().identity(KEY.identity()).sessionId(KEY.sessionId()).input("question");
            try (var app = runtime(primary, summary).authorization(access -> allowed.get()).build()) {
                var result = app.run(spec, request.build());
                assertFalse(allowed.get(), phase.name());
                assertEquals(RunStatus.FAILED, result.status());
                assertEquals(0, primary.sends);
                assertEquals(0, summary.sends);
                assertEquals(phase == Phase.PREPARE ? 0 : 1, summary.prepares);
                assertEquals(phase == Phase.GENERATE ? 1 : 0, summary.estimates);
            }
        }
    }
}
