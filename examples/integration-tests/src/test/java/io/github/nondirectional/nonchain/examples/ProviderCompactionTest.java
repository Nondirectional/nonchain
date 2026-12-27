package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.jtokkit.JtokkitTokenEstimator;
import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.openai.OpenAICompatibleModel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class ProviderCompactionTest {
    private static final String HISTORY = "secret-source " + "deadline <|endoftext|> ".repeat(200);
    private static final List<Message> ENTRIES = List.of(Message.user(HISTORY), Message.assistant("old"),
            Message.user("recent question"), Message.assistant("recent answer"));

    @Test
    void historicalProjectionWithTheRealEncodingReservesSystemAndKeepsTheNewestPairAtTheExactLimit() {
        var counter = JtokkitTokenEstimator.ofModel("gpt-4o");
        var rule = Message.system("Compare dates only");
        var history = new ArrayList<>(ENTRIES);
        history.addFirst(rule);
        var retained = List.of(rule, ENTRIES.get(2), ENTRIES.get(3));
        long limit = retained.stream().mapToLong(counter::countMessage).sum();
        assertEquals(retained, ContextWindow.lastTokens(history, limit, counter::countMessage));
        assertEquals(List.of(rule, ENTRIES.getLast()),
                ContextWindow.lastTokens(history, limit - 1, counter::countMessage));
        assertEquals(HISTORY, history.get(1).text());
    }

    @Test
    void bothWireRequestsMatchTheirActualWindowsAndOnlyThePrimaryCanStream() throws IOException {
        for (boolean stream : List.of(true, false)) {
            for (String path : List.of("fit", "oversize", "service-error")) {
                verify(stream, path);
            }
        }
    }

    private static void verify(boolean stream, String path) throws IOException {
        var key = new SessionKey(new RunIdentity("tenant", "alice"), "reader", "files");
        var calls = new AtomicInteger();
        var observed = new AtomicInteger();
        var sessions = new InMemorySessionStore();
        sessions.append(key, 0, ENTRIES);
        var events = new ArrayList<RunEvent>();
        var traces = new InMemoryTraceStore(1);
        var estimate = JtokkitTokenEstimator.forActiveModel();
        var main = TokenBudget.reserveOutput(100, estimate);
        var auxiliary = TokenBudget.reserveOutput(40, (active, config, input, streaming) -> {
            calls.incrementAndGet();
            return estimate.estimate(active, config, input, streaming);
        });
        int summaryWindow = path.equals("oversize") ? 200 : 8192;
        try (var destination = new ChatEndpoint(false);
             var digest = new ChatEndpoint(path.equals("service-error"), "secret-digest");
             var model = OpenAICompatibleModel.builder().endpoint(destination.url()).apiKey("fixture").model("gpt-4o")
                     .capabilities(ModelCapabilities.of(500, 200, STREAMING, PRIVATE_CONTEXT, MEASURABLE_INPUT))
                     .onRequest(r -> observed.incrementAndGet()).onResponse(r -> observed.incrementAndGet()).build();
             var summarizer = OpenAICompatibleModel.builder().endpoint(digest.url()).apiKey("fixture").model("gpt-4")
                     .capabilities(ModelCapabilities.of(summaryWindow, 100, PRIVATE_CONTEXT, MEASURABLE_INPUT))
                     .maxOutputTokens(30).onRequest(r -> observed.incrementAndGet())
                     .onResponse(r -> observed.incrementAndGet()).build();
             var app = AgentRuntime.builder().sessionStore(sessions).tokenBudget(main)
                     .contextCompactor(ContextCompactor.incremental(summarizer, auxiliary).keepRecentTurns(1))
                     .telemetry(Telemetry.recording(traces, (owner, field, text) -> {
                         observed.incrementAndGet();
                         return text;
                     })).diagnostics((id, failure) -> observed.incrementAndGet()).build()) {
            var spec = AgentSpec.builder().name(key.agentId()).model(model).instructions("private agent").build();
            var text = new StringBuilder();
            var input = RunRequest.builder().identity(key.identity()).sessionId(key.sessionId()).input("compare dates")
                    .allowContentRecording(true).onEvent(events::add);
            if (stream) {
                input.onText(text::append);
            }
            var result = app.run(spec, input.build());
            assertEquals(1, calls.get());
            assertEquals(0, observed.get());
            assertEquals(500, result.contextWindow().orElseThrow());
            assertTrue(result.estimates().getFirst().inputTokens() > 400);
            assertFalse((events.toString() + result + TraceCodec.encode(traces.find(key, result.runId()).orElseThrow()))
                    .contains("secret-"));
            if (path.equals("oversize")) {
                assertTrue(digest.requests().isEmpty());
            } else {
                assertEquals(1, digest.requests().size());
                var request = digest.requests().getFirst();
                assertEquals("gpt-4", request.path("model").asText());
                assertFalse(request.path("stream").asBoolean());
                assertFalse(request.has("tools"));
                assertEquals(30, request.path("max_completion_tokens").asInt());
                var messages = request.path("messages");
                assertEquals(2, messages.size());
                assertTrue(messages.get(1).path("content").asText().contains(HISTORY));
                assertFalse(messages.toString().contains("recent"));
                assertFalse(messages.toString().contains("compare dates"));
                assertFalse(messages.toString().contains("private agent"));
            }
            if (path.equals("fit")) {
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(2, result.estimates().size());
                assertTrue(result.estimates().getLast().fits());
                assertEquals(1, destination.requests().size());
                var request = destination.requests().getFirst();
                assertEquals("gpt-4o", request.path("model").asText());
                assertEquals(stream, request.path("stream").asBoolean());
                assertEquals(100, request.path("max_completion_tokens").asInt());
                var messages = request.path("messages");
                assertEquals(5, messages.size());
                assertTrue(messages.get(0).path("content").asText().contains("private agent"));
                assertEquals("user", messages.get(1).path("role").asText());
                assertTrue(messages.get(1).path("content").asText().contains("secret-digest"));
                assertEquals("recent question", messages.get(2).path("content").asText());
                assertEquals("recent answer", messages.get(3).path("content").asText());
                assertEquals("compare dates", messages.get(4).path("content").asText());
                assertFalse(messages.toString().contains("secret-source"));
                assertEquals(stream ? "answer" : "", text.toString());
                assertEquals(6, sessions.load(key).transcript().entries().size());
            } else {
                assertEquals(RunStatus.BUDGET_EXCEEDED, result.status());
                assertTrue(destination.requests().isEmpty());
                assertEquals("", text.toString());
                assertEquals(1, sessions.load(key).version());
            }
            assertEquals(ENTRIES, sessions.load(key).transcript().entries().subList(0, 4));
        }
    }
}
