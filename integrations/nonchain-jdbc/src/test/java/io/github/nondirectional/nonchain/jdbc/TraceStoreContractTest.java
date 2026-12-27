package io.github.nondirectional.nonchain.jdbc;

import io.github.nondirectional.nonchain.agent.AgentRuntime;
import io.github.nondirectional.nonchain.agent.AgentSpec;
import io.github.nondirectional.nonchain.agent.RunFailure;
import io.github.nondirectional.nonchain.agent.RunRequest;
import io.github.nondirectional.nonchain.agent.RunStatus;
import io.github.nondirectional.nonchain.agent.RunTrace;
import io.github.nondirectional.nonchain.agent.Session;
import io.github.nondirectional.nonchain.agent.Telemetry;
import io.github.nondirectional.nonchain.agent.TraceCodec;
import io.github.nondirectional.nonchain.agent.TraceSpan;
import io.github.nondirectional.nonchain.agent.TraceStore;
import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.TokenUsage;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class TraceStoreContractTest {
    private final JdbcFixture db = new JdbcFixture();
    private final TraceStore store = db.stores.traces();

    static RunTrace trace(RunId id, String marker) {
        var root = new TraceSpan(1, 0, TraceSpan.Kind.RUN, 0, 0, TraceSpan.Outcome.OK,
                1000, 800, Map.of("label", marker));
        var model = new TraceSpan(2, 1, TraceSpan.Kind.MODEL, 1, 0, TraceSpan.Outcome.OK,
                1001, 500, Map.of("tokens", 42));
        var tool = new TraceSpan(3, 2, TraceSpan.Kind.TOOL, 1, 1, TraceSpan.Outcome.OK,
                1002, 100, Map.of("result", "结果", "error", false));
        return new RunTrace(id, RunStatus.COMPLETED, 1, OptionalLong.of(8192),
                Optional.of(new TokenUsage(42, 2)), Optional.empty(), List.of(root, model, tool));
    }

    @Test
    void recordAndGetTraceRoundTrip() {
        var trace = trace(RunId.create(), "查询");
        store.save(db.key, trace);
        var restored = db.reopen().traces().find(db.key, trace.runId()).orElseThrow();
        assertEquals(trace, restored);
        assertEquals(restored.spans().get(1).id(), restored.spans().getLast().parentId());
        assertEquals(Session.empty(db.key), db.stores.sessions().load(db.key));
        db.stores.clear(db.key, 0);
        assertEquals(trace, store.find(db.key, trace.runId()).orElseThrow());
    }

    @Test
    void attributesWithMessagesRoundTrip() {
        var usage = new TokenUsage(88, 11);
        var response = new ModelResponse("raw-answer", "raw-thinking", List.of(), StopReason.STOP, Optional.of(usage));
        var model = ScriptedChatModel.of(response, response, response);
        var spec = AgentSpec.builder().name(db.key.agentId()).instructions("raw-system").model(model).build();
        for (int i = 0; i < 3; i++) {
            var request = RunRequest.builder().identity(db.key.identity()).sessionId(db.key.sessionId())
                    .input("raw-user").allowContentRecording(i > 0).privateContext(i == 2).build();
            var telemetry = Telemetry.recording(store, (owner, field, value) -> "masked-" + field);
            try (var runtime = AgentRuntime.builder().sessionStore(db.stores.sessions()).telemetry(telemetry).build()) {
                var result = runtime.run(spec, request);
                assertEquals(RunStatus.COMPLETED, result.status());
                var saved = db.reopen().traces().find(db.key, result.runId()).orElseThrow();
                assertEquals(usage, saved.usage().orElseThrow());
                var attributes = saved.spans().getLast().attributes();
                if (i == 1) {
                    assertEquals("masked-ANSWER", attributes.get("answer"));
                    assertEquals(List.of(Map.of("role", "SYSTEM", "content", "masked-SYSTEM"),
                            Map.of("role", "USER", "content", "masked-USER")), attributes.get("messages"));
                } else {
                    assertFalse(TraceCodec.encode(saved).contains("masked-"));
                }
                assertFalse(TraceCodec.encode(saved).contains("raw-"));
            }
        }
        model.assertExhausted();
        assertEquals(3, db.stores.sessions().load(db.key).version());
    }

    @Test
    void errorSpanRoundTrip() {
        var model = ScriptedChatModel.builder().fail(() -> new RuntimeException("raw-error")).build();
        var spec = AgentSpec.builder().name(db.key.agentId()).model(model).build();
        var request = RunRequest.builder().identity(db.key.identity()).sessionId(db.key.sessionId()).input("ask").build();
        try (var runtime = AgentRuntime.builder().telemetry(Telemetry.metadata(store)).build()) {
            var result = runtime.run(spec, request);
            var persisted = db.reopen().traces().find(db.key, result.runId()).orElseThrow();
            assertEquals(RunStatus.FAILED, persisted.status());
            assertEquals(RunFailure.MODEL_ERROR, persisted.failure().orElseThrow());
            assertEquals(TraceSpan.Outcome.ERROR, persisted.spans().getLast().outcome());
            assertFalse(TraceCodec.encode(persisted).contains("raw-error"));
        }
    }

    @Test
    void recordIsIdempotent() throws Exception {
        var id = RunId.create();
        var first = trace(id, "first");
        var latest = trace(id, "latest");
        store.save(db.key, first);
        store.save(db.key, first);
        assertEquals(first, store.find(db.key, id).orElseThrow());
        db.reopen().traces().save(db.key, latest);
        assertEquals(latest, store.find(db.key, id).orElseThrow());
        try (var connection = db.source.getConnection();
             var query = connection.prepareStatement("SELECT COUNT(*) FROM nonchain_trace_v1 WHERE run_id = ?")) {
            query.setString(1, id.toString());
            try (var rows = query.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(1, rows.getInt(1));
            }
        }
    }

    @Test
    void multipleRuntimeIdsIsolated() {
        var a = trace(RunId.create(), "a");
        var b = trace(RunId.create(), "b");
        store.save(db.key, a);
        store.save(db.key, b);
        assertEquals(a, store.find(db.key, a.runId()).orElseThrow());
        assertEquals(b, store.find(db.key, b.runId()).orElseThrow());
    }

    @Test
    void getTraceReturnsEmptyForUnknown() {
        assertTrue(store.find(db.key, RunId.create()).isEmpty());
        assertTrue(store.find(db.key, null).isEmpty());
    }

    @Test
    void persistedTraceIsJsonSerializable() {
        var trace = trace(RunId.create(), "sys");
        store.save(db.key, trace);
        var json = TraceCodec.encode(store.find(db.key, trace.runId()).orElseThrow());
        assertEquals(trace, TraceCodec.decode(json));
        assertFalse(json.contains(db.key.sessionId()));
    }

    @Test
    void recordNullIsNoop() {
        var trace = trace(RunId.create(), "keep");
        store.save(db.key, trace);
        store.save(db.key, null);
        assertEquals(trace, store.find(db.key, trace.runId()).orElseThrow());
    }

    @Test
    void explicitOwnerSeparatesIdenticalRunIds() {
        var id = RunId.create();
        var keys = db.scopes();
        for (int i = 0; i < keys.size(); i++) {
            assertTrue(store.find(keys.get(i), id).isEmpty());
            store.save(keys.get(i), trace(id, "owner " + i));
        }
        for (int i = 0; i < keys.size(); i++) {
            assertEquals(trace(id, "owner " + i), db.reopen().traces().find(keys.get(i), id).orElseThrow());
        }
    }
}
