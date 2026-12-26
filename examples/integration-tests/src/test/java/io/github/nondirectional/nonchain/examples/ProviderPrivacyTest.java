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
import io.github.nondirectional.nonchain.agent.TraceCodec;
import io.github.nondirectional.nonchain.openai.OpenAICompatibleModel;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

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
}
