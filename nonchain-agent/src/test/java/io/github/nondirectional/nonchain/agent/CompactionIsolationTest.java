package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class CompactionIsolationTest {
    private static final SessionKey ALICE = new SessionKey(new RunIdentity("t", "alice"), "reader", "files");
    private static final SessionKey BOB = new SessionKey(new RunIdentity("t", "bob"), "reader", "files");
    private static final ModelConfig CONFIG = new ModelConfig("private",
            ModelCapabilities.of(1024, 128, ModelCapabilities.Feature.values()));

    private static RunRequest input(SessionKey owner) {
        String name = owner.identity().userId();
        var builder = RunRequest.builder().identity(owner.identity()).sessionId(owner.sessionId())
                .input("question-" + name).allowContentRecording(true);
        return (owner == ALICE ? builder.onText(ignored -> {}) : builder).build();
    }

    @Test
    void simultaneousSummariesOfTheSameExternalSessionStayWithTheirOwnRun() {
        var store = new InMemorySessionStore();
        var traces = new InMemoryTraceStore(2);
        var shared = new CyclicBarrier(2);
        var summaries = new AtomicInteger();
        var models = new AtomicInteger();
        var recorded = new AtomicInteger();
        for (var key : List.of(ALICE, BOB)) {
            store.append(key, 0, List.of(Message.user("secret-old-" + key.identity().userId()),
                    Message.assistant("previous answer")));
        }
        var summary = new AbstractChatModel(CONFIG) {
            @Override protected ModelResponse doGenerate(ModelRequest request) {
                summaries.incrementAndGet();
                String data = request.messages().getLast().text();
                boolean alice = data.contains("secret-old-alice");
                boolean bob = data.contains("secret-old-bob");
                assertNotEquals(alice, bob);
                assertFalse(data.contains("question-") || data.contains("secret-reference"));
                try {
                    shared.await(5, TimeUnit.SECONDS);
                } catch (Exception failed) {
                    throw new AssertionError(failed);
                }
                return ModelResponse.text(alice ? "secret-summary-alice" : "secret-summary-bob");
            }
        };
        var main = new AbstractChatModel(CONFIG) {
            @Override protected ModelResponse doGenerate(ModelRequest request) {
                models.incrementAndGet();
                var messages = request.messages();
                assertTrue(request.privateContext());
                assertEquals(3, messages.size());
                String digest = messages.get(1).text();
                boolean alice = messages.getLast().text().equals("question-alice");
                assertEquals(alice, digest.contains("secret-summary-alice"));
                assertEquals(!alice, digest.contains("secret-summary-bob"));
                assertFalse(digest.contains("secret-old-"));
                return ModelResponse.text(alice ? "alice" : "bob");
            }

            @Override protected ModelResponse doStream(ModelRequest request, Consumer<ModelDelta> listener) {
                return doGenerate(request);
            }
        };
        var spec = AgentSpec.builder().name("reader").model(main).build();
        var budget = TokenBudget.reserveOutput(128, (m, config, request, streaming) ->
                m == main && request.messages().stream().anyMatch(message -> message.text().startsWith("secret-old-"))
                        ? 1000 : 100);
        try (var app = AgentRuntime.builder().sessionStore(store).maxConcurrentAsyncRuns(2)
                .contextProvider(host -> ContextSnapshot.of("", List.of("secret-reference-" + host.identity().userId())))
                .tokenBudget(budget).contextCompactor(ContextCompactor.incremental(summary).keepRecentTurns(0))
                .telemetry(Telemetry.recording(traces, (owner, field, text) -> {
                    recorded.incrementAndGet();
                    return text;
                })).build()) {
            var a = app.start(spec, input(ALICE), ignored -> {});
            var b = app.start(spec, input(BOB), ignored -> {});
            var left = a.await();
            var right = b.await();
            assertNotEquals(left.runId(), right.runId());
            assertEquals(2, summaries.get());
            assertEquals(2, models.get());
            assertEquals(0, recorded.get());
            for (var key : List.of(ALICE, BOB)) {
                var result = key == ALICE ? left : right;
                String name = key.identity().userId();
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(name, result.output());
                assertEquals(List.of(Message.user("secret-old-" + name), Message.assistant("previous answer"),
                        Message.user("question-" + name), Message.assistant(name)), store.load(key).transcript().entries());
                assertFalse(TraceCodec.encode(traces.find(key, result.runId()).orElseThrow()).contains("secret-"));
                assertTrue(traces.find(key == ALICE ? BOB : ALICE, result.runId()).isEmpty());
            }
        }
    }
}
