package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class CompactionGuardTest {
    private record Empty() {}
    private static final SessionKey KEY = new SessionKey(new RunIdentity("tenant", "user"), "bot", "home");
    private static final List<Message> OLD = List.of(Message.user("old"),
            Message.assistant("", List.of(new ToolCall("q", "read", "{}"), new ToolCall("z", "read", "{}"))),
            Message.toolResult("q", "past one"), Message.toolResult("z", "past two"), Message.assistant("closed"));

    private static RunRequest.Builder input() {
        return RunRequest.builder().identity(KEY.identity()).sessionId(KEY.sessionId()).input("current constraint");
    }

    private static AgentSpec agent(ChatModel model) {
        return AgentSpec.builder().name(KEY.agentId()).model(model).instructions("secret-agent")
                .tools(Tool.define("read", "read", Empty.class, String.class, (ctx, arg) -> "ok")).build();
    }

    private static InMemorySessionStore history() {
        var store = new InMemorySessionStore();
        store.append(KEY, 0, OLD);
        return store;
    }

    private static TokenBudget mainBudget() {
        return TokenBudget.reserveOutput(1024, (model, config, request, stream) ->
                request.messages().contains(OLD.getFirst()) ? 8000 : 100);
    }

    @Test
    void recentTurnsAndUnfinishedHistoryRemainVerbatimAndTheSummaryCostsACall() throws IOException {
        var store = history();
        var recent = List.of(Message.user("recent question"), Message.assistant("recent answer"), Message.user("pending"));
        store.append(KEY, 1, recent);
        var calls = ModelResponse.tools(List.of(new ToolCall("read1", "read", "{}"))).withUsage(new TokenUsage(7, 5));
        var model = ScriptedChatModel.of(calls);
        var summary = ScriptedChatModel.of(ModelResponse.text("secret-summary").withUsage(new TokenUsage(3, 2)));
        try (var app = AgentRuntime.builder().tokenBudget(mainBudget()).contextCompactor(
                ContextCompactor.incremental(summary).keepRecentTurns(1)).authorization(a -> true)
                .contextProvider(ctx -> ContextSnapshot.of("secret-platform", List.of("secret-reference")))
                .sessionStore(store).build()) {
            var result = app.run(agent(model), input().modelCallBudget(2).build());
            assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
            assertEquals(1, result.steps().size());
            assertEquals(Optional.of(new TokenUsage(10, 7)), result.usage());
            assertEquals(2, store.load(KEY).version());
            var raw = summary.calls().getFirst().request().messages().getLast().text();
            assertFalse(raw.contains("secret-") || raw.contains("recent") || raw.contains("pending"));
            assertTrue(raw.contains("past one") && raw.contains("past two"));
            var sent = model.calls().getFirst().request().messages();
            assertTrue(sent.getFirst().text().startsWith("secret-platform"));
            assertEquals(Message.system("secret-agent"), sent.get(1));
            var data = (Map<?, ?>) StoredJson.read(sent.get(2).text().split("\n", 2)[1]);
            assertEquals(5L, data.get("historyMessages"));
            assertEquals(List.of("USER", "ASSISTANT", "TOOL"), data.get("sourceRoles"));
            assertEquals(recent, sent.subList(3, 6));
            assertEquals(Message.user("current constraint"), sent.getLast());
            summary.assertExhausted();
            model.assertExhausted();
        }
    }

    @Test
    void neitherUnfinishedQuestionsNorImageContentAreSilentlyConvertedToText() {
        for (var source : List.of(List.of(Message.user("old")),
                List.of(Message.user(new ImageUrlPart(URI.create("https://example.invalid/private"))),
                        Message.assistant("answer")),
                List.of(Message.user(ImagePart.of("image/png", new byte[]{1, 2, 3})), Message.assistant("done")))) {
            var store = new InMemorySessionStore();
            store.append(KEY, 0, source);
            var model = ScriptedChatModel.of();
            var summary = ScriptedChatModel.of(ModelResponse.text("unexpected"));
            var summaryEstimates = new AtomicInteger();
            try (var app = AgentRuntime.builder().sessionStore(store)
                    .tokenBudget(TokenBudget.reserveOutput(10, (m, c, r, stream) ->
                            m == summary ? summaryEstimates.incrementAndGet() : Long.MAX_VALUE))
                    .contextCompactor(ContextCompactor.incremental(summary).keepRecentTurns(0)).build()) {
                var result = app.run(agent(model), input().build());
                assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
                assertEquals(0, summaryEstimates.get());
                assertEquals(1, result.estimates().size());
                assertEquals(0, summary.callCount());
                assertEquals(0, model.callCount());
                assertEquals(source, store.load(KEY).transcript().entries());
            }
        }
    }

    @Test
    void onlyTheCompleteTextPrefixBeforeTheFirstImageCanBeSummarized() {
        var store = history();
        var pinned = List.of(Message.user(new TextPart("image instruction"),
                        new ImageUrlPart(URI.create("https://example.invalid/private")),
                        ImagePart.of("image/png", new byte[]{1, 2, 3})),
                Message.assistant("image answer"), Message.user("later"), Message.assistant("response"));
        store.append(KEY, 1, pinned);
        var model = ScriptedChatModel.of(ModelResponse.text("done"));
        var summary = ScriptedChatModel.of(ModelResponse.text("old digest"));
        try (var app = AgentRuntime.builder().sessionStore(store).tokenBudget(mainBudget())
                .contextCompactor(ContextCompactor.incremental(summary).keepRecentTurns(0)).build()) {
            var result = app.run(agent(model), input().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            var data = summary.calls().getFirst().request().messages().getLast().text();
            assertTrue(data.contains("past one"));
            for (var marker : List.of("private", "image", "AQID", "later", "response")) {
                assertFalse(data.contains(marker), marker);
            }
            var sent = model.calls().getFirst().request().messages();
            assertEquals(pinned, sent.subList(sent.size() - pinned.size() - 1, sent.size() - 1));
            assertEquals(Message.user("current constraint"), sent.getLast());
            assertEquals(1, summary.callCount());
            assertEquals(1, model.callCount());
        }
    }

    @Test
    void aPassLimitCanStopBeforeAnOtherwiseAvailableSummary() {
        var summary = ScriptedChatModel.of();
        var model = ScriptedChatModel.of();
        try (var app = AgentRuntime.builder().tokenBudget(mainBudget()).sessionStore(history())
                .contextProvider(ctx -> ContextSnapshot.of("platform", List.of("ref1", "ref2", "ref3")))
                .contextCompactor(ContextCompactor.incremental(summary).keepRecentTurns(0).maxPasses(1)).build()) {
            var result = app.run(agent(model), input().build());
            assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
            assertEquals(2, result.estimates().size());
            assertEquals(0, summary.callCount());
            assertEquals(0, model.callCount());
        }
    }

    @Test
    void preparationOrEstimationCannotBypassPrivateInputTheOutputLimitOrTheCurrentWindow() {
        for (String change : List.of("private", "cap", "tools", "cancellation", "message", "config", "window",
                "unsupported", "unknown", "estimate", "exception", "oversize", "negative")) {
            var events = new ArrayList<RunEvent>();
            var prepared = new AtomicInteger();
            var estimates = new AtomicInteger();
            var sends = new AtomicInteger();
            var narrowed = new AtomicBoolean();
            var diagnostic = new AtomicInteger();
            var model = ScriptedChatModel.of();
            var summarizer = new ChatModel() {
                @Override public ModelConfig config() {
                    return new ModelConfig(change.equals("config") && prepared.get() > 0 ? "other" : "summary",
                            ModelCapabilities.of(200, 90, PRIVATE_CONTEXT, MEASURABLE_INPUT));
                }

                @Override public ModelCapabilities capabilities() {
                    return switch (change) {
                        case "unsupported" -> ModelCapabilities.of(200, 60, MEASURABLE_INPUT);
                        case "unknown" -> ModelCapabilities.unknown(MEASURABLE_INPUT, PRIVATE_CONTEXT);
                        default -> ModelCapabilities.of(narrowed.get() ? 80 : 100, 60, MEASURABLE_INPUT, PRIVATE_CONTEXT);
                    };
                }

                @Override public ModelRequest prepare(ModelRequest request) {
                    prepared.incrementAndGet();
                    var builder = request.toBuilder();
                    return switch (change) {
                        case "private" -> builder.privateContext(false).build();
                        case "cap" -> builder.maxOutputTokens(21).build();
                        case "tools" -> builder.tools(agent(model).tools().schemas()).build();
                        case "cancellation" -> builder.cancellation(() -> false).build();
                        case "message" -> builder.messages(List.of(Message.user("rewrite"))).build();
                        case "exception" -> throw new AssertionError("secret-summary-error");
                        default -> request;
                    };
                }

                @Override public ModelResponse generate(ModelRequest request) {
                    sends.incrementAndGet();
                    return ModelResponse.text("unexpected");
                }

                @Override public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> listener) {
                    return generate(request);
                }
            };
            var auxiliary = TokenBudget.reserveOutput(20, (active, config, r, stream) -> {
                estimates.incrementAndGet();
                assertEquals(20, r.maxOutputTokens());
                if (change.equals("window")) {
                    narrowed.set(true);
                }
                return switch (change) {
                    case "estimate" -> throw new IllegalStateException("secret-price");
                    case "oversize" -> 81;
                    case "negative" -> -1;
                    default -> 80;
                };
            });
            try (var app = AgentRuntime.builder().sessionStore(history()).tokenBudget(mainBudget())
                    .diagnostics((id, error) -> diagnostic.incrementAndGet()).contextCompactor(
                            ContextCompactor.incremental(summarizer, auxiliary).keepRecentTurns(0)).build()) {
                var result = app.run(agent(model), input().onEvent(events::add).build());
                assertEquals(RunStatus.BUDGET_EXCEEDED, result.status(), change);
                assertEquals(0, model.callCount());
                assertEquals(0, sends.get(), change);
                assertEquals(0, diagnostic.get());
                assertEquals(List.of("unsupported", "unknown").contains(change) ? 0 : 1, prepared.get(), change);
                assertEquals(List.of("window", "oversize", "estimate", "negative").contains(change) ? 1 : 0,
                        estimates.get(), change);
                assertFalse(events.toString().contains("secret-"));
                assertEquals(8192, result.contextWindow().orElseThrow());
            }
        }
    }

    @Test
    void cancellationAndRevocationBeforeAndAfterSummaryNeverStartAnInvalidRequest() {
        for (String stage : List.of("start", "estimate", "generate", "finish", "dependency")) {
            for (boolean cancel : List.of(true, false)) {
                var events = new ArrayList<RunEvent>();
                var stopped = new AtomicBoolean();
                var model = ScriptedChatModel.of();
                var summary = ScriptedChatModel.builder().respond(call -> {
                    if (stage.equals("dependency")) {
                        throw new CancellationException("secret-independent");
                    }
                    stopped.set(stage.equals("generate"));
                    return ModelResponse.text("secret-summary").withUsage(new TokenUsage(5, 3));
                }).build();
                var auxiliary = TokenBudget.reserveOutput(20, (active, config, r, stream) -> {
                    if (stage.equals("estimate")) {
                        stopped.set(true);
                    }
                    return 1;
                });
                var request = input().cancellation(() -> stopped.get() && cancel).onEvent(event -> {
                    events.add(event);
                    if (stage.equals("start") && event instanceof RunEvent.CompactionStarted
                            || stage.equals("finish") && event instanceof RunEvent.CompactionFinished) {
                        stopped.set(true);
                    }
                    if (stage.equals("generate") && cancel && event instanceof RunEvent.CompactionFinished) {
                        stopped.set(false); // Must not erase a previously observed cancellation.
                    }
                });
                try (var app = AgentRuntime.builder().sessionStore(history()).tokenBudget(mainBudget())
                        .authorization(a -> cancel || !stopped.get()).contextCompactor(
                                ContextCompactor.incremental(summary, auxiliary).keepRecentTurns(0)).build()) {
                    var result = app.start(agent(model), request.build(), ignored -> {}).await();
                    var expected = stage.equals("dependency") ? RunStatus.BUDGET_EXCEEDED
                            : cancel ? RunStatus.CANCELLED : RunStatus.FAILED;
                    assertEquals(expected, result.status(), stage);
                    assertEquals(0, model.callCount());
                    assertEquals(List.of("start", "estimate").contains(stage) ? 0 : 1, summary.callCount(), stage);
                    assertEquals(0, events.stream().filter(RunEvent.ModelStarted.class::isInstance).count());
                    assertEquals(1, events.stream().filter(RunEvent.CompactionFinished.class::isInstance).count());
                    assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
                    assertFalse((result.toString() + events).contains("secret-"));
                }
            }
        }
    }
}
