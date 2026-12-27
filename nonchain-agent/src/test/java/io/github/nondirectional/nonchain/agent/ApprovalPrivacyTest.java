package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ApprovalPrivacyTest {
    private record Private(String body) {
        Private {
            body = "bound-only-" + body;
        }
    }

    @Test
    void onlyOriginalApprovedContentMayReachOptedInTraces() {
        for (var answer : List.of("approve", "reject", "throw", "failed")) {
            var approved = answer.equals("approve");
            var item = new AtomicReference<ApprovalRequest>();
            var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("mail-id", "mail",
                    "{\"body\":\"raw-private\"}"))), ModelResponse.text("done"));
            class Service {
                @ToolDef(name = "mail", description = "mail", approvalRequired = true)
                public String send(ToolContext ctx, Private data) {
                    return "sent";
                }
            }
            var spec = parent(model).tools(ToolCatalog.scan(new Service())).build();
            var sessions = new InMemorySessionStore();
            var traces = new InMemoryTraceStore(1);
            var events = new ArrayList<RunEvent>();
            var observed = new ArrayList<String>();
            var errors = new ArrayList<RuntimeException>();
            var text = new StringBuilder();
            var request = request().onEvent(events::add).onText(text::append).allowContentRecording(true).build();
            try (var app = AgentRuntime.builder().authorization(a -> true).sessionStore(sessions)
                    .diagnostics((id, failure) -> errors.add(failure))
                    .telemetry(Telemetry.recording(traces, (owner, field, raw) -> {
                        observed.add(raw);
                        return raw;
                    })).approvalHandler(r -> {
                        item.set(r);
                        var fault = new IllegalStateException("approval-channel-secret");
                        return switch (answer) {
                            case "approve" -> CompletableFuture.completedFuture(r.approve());
                            case "reject" -> CompletableFuture.completedFuture(r.reject());
                            case "throw" -> throw fault;
                            default -> CompletableFuture.failedFuture(fault);
                        };
                    }).build()) {
                var result = app.run(spec, request);
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals("bound-only-raw-private", item.get().arguments().get("body"));
                assertEquals("done", text.toString());
                assertTrue(errors.isEmpty());
                var key = item.get().session();
                var trace = TraceCodec.encode(traces.find(key, result.runId()).orElseThrow());
                assertEquals(approved, trace.contains("raw-private"));
                assertEquals(approved, observed.toString().contains("raw-private"));
                var saved = TranscriptCodec.encode(sessions.load(key).transcript());
                var wire = TranscriptCodec.encode(new Transcript(model.calls().getLast().request().messages()));
                var view = events.toString() + observed + trace + saved + wire + result + result.steps();
                for (var marker : List.of("bound-only-", "approval-channel-secret", "ApprovalRequest", "ApprovalDecision")) {
                    assertFalse(view.contains(marker), marker);
                }
                assertFalse(events.toString().contains("raw-private"));
                model.assertExhausted();
            }
        }
    }
}
