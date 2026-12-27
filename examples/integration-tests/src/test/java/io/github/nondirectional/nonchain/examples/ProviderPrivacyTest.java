package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.AgentRuntime;
import io.github.nondirectional.nonchain.agent.AgentSpec;
import io.github.nondirectional.nonchain.agent.ContextSnapshot;
import io.github.nondirectional.nonchain.agent.InMemorySessionStore;
import io.github.nondirectional.nonchain.agent.InMemoryTraceStore;
import io.github.nondirectional.nonchain.agent.RunEvent;
import io.github.nondirectional.nonchain.agent.RunFailure;
import io.github.nondirectional.nonchain.agent.RunIdentity;
import io.github.nondirectional.nonchain.agent.RunNotice;
import io.github.nondirectional.nonchain.agent.RunRequest;
import io.github.nondirectional.nonchain.agent.RunStatus;
import io.github.nondirectional.nonchain.agent.Session;
import io.github.nondirectional.nonchain.agent.SessionKey;
import io.github.nondirectional.nonchain.agent.Telemetry;
import io.github.nondirectional.nonchain.agent.TokenBudget;
import io.github.nondirectional.nonchain.agent.Tool;
import io.github.nondirectional.nonchain.agent.TraceCodec;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.openai.OpenAICompatibleModel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class ProviderPrivacyTest {
    @Test
    void sdkErrorsOnBothTransportsCannotPublishPrivateInputOrDiagnostics() throws IOException {
        var sessions = new InMemorySessionStore();
        var traces = new InMemoryTraceStore(2);
        var loads = new AtomicInteger();
        var adapterObservers = new AtomicInteger();
        var agentObservers = new AtomicInteger();
        var authorizedOutput = new AtomicInteger();
        var identity = new RunIdentity("secret-tenant", "secret-user");
        try (var server = new ChatEndpoint(true);
             var model = OpenAICompatibleModel.builder().endpoint(server.url()).apiKey("fixture").model("model")
                     .onRequest(request -> adapterObservers.incrementAndGet())
                     .onResponse(response -> adapterObservers.incrementAndGet()).build();
             var app = AgentRuntime.builder().sessionStore(sessions).contextProvider(context -> {
                 loads.incrementAndGet();
                 return ContextSnapshot.of("secret-platform", List.of("secret-reference"));
             }).telemetry(Telemetry.recording(traces, (key, field, raw) -> {
                 agentObservers.incrementAndGet();
                 return raw;
             })).diagnostics((id, failure) -> agentObservers.incrementAndGet()).build()) {
            var spec = AgentSpec.builder().name("bot").model(model).instructions("secret-agent").build();
            for (boolean streaming : List.of(false, true)) {
                var events = new ArrayList<RunEvent>();
                var notices = new ArrayList<RunNotice>();
                var request = RunRequest.builder().identity(identity).sessionId("secret-home").input("secret-input")
                        .allowContentRecording(true).onEvent(events::add)
                        .notice("ui", "secret-notice").onNotice(notices::add);
                if (streaming) {
                    request.onText(text -> authorizedOutput.incrementAndGet())
                            .onThinking(text -> authorizedOutput.incrementAndGet());
                }
                var input = request.build();
                var result = streaming ? app.start(spec, input, ignored -> {}).await() : app.run(spec, input);
                var id = result.runId();
                assertEquals(RunStatus.FAILED, result.status());
                assertEquals(Optional.of(RunFailure.MODEL_ERROR), result.failure());
                assertEquals(List.of(new RunEvent.Started(id), new RunEvent.StepStarted(id, 1),
                        new RunEvent.ModelStarted(id, 1), new RunEvent.ModelFailed(id, 1, false),
                        new RunEvent.Terminal(id, RunStatus.FAILED, 0)), events);
                var key = SessionKey.of(spec, input);
                assertEquals(Session.empty(key), sessions.load(key));
                assertEquals(List.of(new RunNotice(id, "ui", "secret-notice")), notices);
                assertEquals("", result.output());
                assertTrue(result.steps().isEmpty());
                var trace = traces.find(key, id).orElseThrow();
                assertEquals(result.failure(), trace.failure());
                assertFalse((TraceCodec.encode(trace) + result + events + notices).contains("secret-"));
                assertEquals(streaming ? 2 : 1, server.requests().size());
                var wire = server.requests().getLast();
                assertEquals(streaming, wire.path("stream").asBoolean());
                assertFalse(wire.toString().contains("secret-notice"));
                var messages = wire.path("messages");
                assertEquals(3, messages.size());
                assertEquals("system", messages.get(0).path("role").asText());
                assertTrue(messages.get(0).path("content").asText().startsWith("secret-platform\n"));
                assertTrue(messages.get(0).path("content").asText().endsWith("secret-agent"));
                assertEquals("user", messages.get(1).path("role").asText());
                assertEquals("[Host reference data]\n[\"secret-reference\"]", messages.get(1).path("content").asText());
                assertEquals("secret-input", messages.get(2).path("content").asText());
            }
            assertEquals(2, loads.get());
            assertEquals(0, adapterObservers.get());
            assertEquals(0, agentObservers.get());
            assertEquals(0, authorizedOutput.get());
        }
    }

    private record Lookup(String value) {}

    @Test
    void outputReservationsAndPrivateObserverSuppressionAreLimitedToTheCurrentRequest() throws IOException {
        var features = ModelCapabilities.of(8192, 100, STREAMING, TOOLS, PRIVATE_CONTEXT,
                MULTIPLE_SYSTEM_MESSAGES, MEASURABLE_INPUT);
        var adapterStarts = new ArrayList<ModelRequest>();
        var adapterAnswers = new AtomicInteger();
        var agentContent = new ArrayList<String>();
        var traces = new InMemoryTraceStore(5);
        var telemetry = Telemetry.recording(traces, (owner, field, value) -> {
            agentContent.add(value);
            return value;
        });
        var tool = Tool.define("lookup_fixture", "example argument", Lookup.class, String.class, (ctx, input) -> "ok");
        var identity = new RunIdentity("tenant", "alice");
        try (var server = new ChatEndpoint(false, "secret-reference");
             var model = OpenAICompatibleModel.builder().endpoint(server.url()).apiKey("fixture").model("model")
                     .capabilities(features).maxOutputTokens(30).onRequest(adapterStarts::add)
                     .onResponse(response -> adapterAnswers.incrementAndGet()).build();
             var app = AgentRuntime.builder().authorization(access -> true).telemetry(telemetry)
                     .contextProvider(ctx -> ContextSnapshot.of("platform", List.of("secret-reference")))
                     .tokenBudget(TokenBudget.reserveOutput(12, (active, settings, request, streaming) -> 1)).build();
             var ordinary = AgentRuntime.builder().telemetry(telemetry)
                     .tokenBudget(TokenBudget.reserveOutput(50, (active, settings, request, streaming) -> 1)).build()) {
            var spec = AgentSpec.builder().name("bot").model(model).instructions("agent").tools(tool).build();
            for (boolean stream : List.of(false, true)) {
                var events = new ArrayList<RunEvent>();
                var output = new StringBuilder();
                var builder = RunRequest.builder().identity(identity).sessionId("home").input("test")
                        .allowContentRecording(true).onEvent(events::add).notice("ui", "local-only");
                if (stream) {
                    builder.onText(output::append);
                }
                var request = builder.build();
                var result = app.run(spec, request);
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals("secret-reference", result.output());
                assertEquals(stream ? "secret-reference" : "", output.toString());
                assertEquals(12, result.estimates().getFirst().maxOutputTokens());
                var trace = traces.find(SessionKey.of(spec, request), result.runId()).orElseThrow();
                assertFalse((TraceCodec.encode(trace) + events + result).contains("secret-reference"));
                assertTrue(agentContent.isEmpty());
                assertTrue(adapterStarts.isEmpty());
                assertEquals(0, adapterAnswers.get());
                assertEquals(stream ? 2 : 1, server.requests().size());
                var body = server.requests().getLast();
                assertEquals(12, body.path("max_completion_tokens").asInt());
                assertEquals(stream, body.path("stream").asBoolean());
                assertFalse(body.toString().contains("local-only"));
                var messages = body.path("messages");
                assertEquals(4, messages.size());
                assertEquals("system", messages.get(0).path("role").asText());
                assertTrue(messages.get(0).path("content").asText().startsWith("platform"));
                assertEquals("agent", messages.get(1).path("content").asText());
                assertEquals("user", messages.get(2).path("role").asText());
                assertTrue(messages.get(2).path("content").asText().contains("secret-reference"));
                var function = body.path("tools").get(0).path("function");
                assertEquals("lookup_fixture", function.path("name").asText());
                assertEquals("example argument", function.path("description").asText());
                assertEquals("value", function.path("parameters").path("required").get(0).asText());
                assertEquals("string", function.path("parameters").path("properties").path("value").path("type").asText());
            }

            var normal = RunRequest.builder().identity(identity).sessionId("two").input("public")
                    .allowContentRecording(true).build();
            assertEquals("secret-reference", ordinary.run(spec, normal).output());
            assertFalse(agentContent.isEmpty());
            assertEquals("secret-reference", model.chat("direct"));
            assertEquals(30, model.config().maxOutputTokens());
            assertEquals(30, server.requests().get(2).path("max_completion_tokens").asInt());
            assertEquals(30, server.requests().get(3).path("max_completion_tokens").asInt());
            assertEquals(2, adapterStarts.size());
            assertEquals(2, adapterAnswers.get());
            try (var noDefault = OpenAICompatibleModel.builder().endpoint(server.url()).apiKey("fixture").model("other")
                    .capabilities(features).build()) {
                var other = AgentSpec.builder().name("bot").model(noDefault).build();
                assertEquals(RunStatus.COMPLETED, ordinary.run(other, normal).status());
                assertEquals(50, server.requests().get(4).path("max_completion_tokens").asInt());
                assertEquals("secret-reference", noDefault.chat("direct"));
                assertFalse(server.requests().get(5).has("max_completion_tokens"));
            }
            assertThrows(IllegalArgumentException.class, () -> OpenAICompatibleModel.builder()
                    .endpoint(server.url()).apiKey("fixture").model("invalid").maxOutputTokens(0).build());
            assertEquals(6, server.requests().size());
        }
    }
}
