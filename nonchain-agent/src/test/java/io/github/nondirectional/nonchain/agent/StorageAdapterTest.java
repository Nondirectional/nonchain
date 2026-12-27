package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ToolCall;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class StorageAdapterTest {
    private final SessionKey key = new SessionKey(new RunIdentity("t", "u"), "agent", "session");
    private final List<String> batches = new ArrayList<>();
    private final EncodedSessionStore sessions = new EncodedSessionStore() {
        @Override public Session load(SessionKey owner) {
            return snapshot(owner, batches.size(), batches);
        }

        @Override protected long appendBatch(SessionKey owner, long version, String batch) {
            assertSame(key, owner);
            if (batches.size() != version) {
                throw new SessionConflictException();
            }
            batches.add(batch);
            return batches.size();
        }
    };

    @Test
    void versionedBatchesAssembleInOrderAndValidateEachGroupIndependently() {
        var ask = Message.user("询问");
        var call = Message.assistant("", List.of(new ToolCall("id", "weather", "{}")));
        var result = Message.toolResult("id", "晴天");
        for (var bad : List.of(List.<Message>of(), List.of(Message.system("private")), List.of(call), List.of(result))) {
            assertThrows(IllegalArgumentException.class, () -> sessions.append(key, 0, bad));
        }
        assertThrows(IllegalArgumentException.class, () -> sessions.append(key, -1, List.of(ask)));
        assertThrows(NullPointerException.class, () -> sessions.append(null, 0, List.of(ask)));
        assertTrue(batches.isEmpty());
        assertEquals(1, sessions.append(key, 0, List.of(ask)));
        assertThrows(SessionConflictException.class, () -> sessions.append(key, 0, List.of(ask)));
        assertEquals(2, sessions.append(key, 1, List.of(call, result)));
        assertEquals(new Session(key, 2, new Transcript(List.of(ask, call, result))), sessions.load(key));
        assertEquals(TranscriptCodec.encode(new Transcript(List.of(ask))), batches.getFirst());
        batches.add(TranscriptCodec.encode(new Transcript(List.of())));
        assertThrows(IllegalArgumentException.class, () -> sessions.load(key));
        batches.set(2, "secret");
        assertFalse(assertThrows(IllegalArgumentException.class, () -> sessions.load(key)).toString().contains("secret"));
    }

    @Test
    void traceCallsUseOwnerAndCanonicalIdAndRejectMismatchedRecords() {
        var id = RunId.create();
        var trace = new RunTrace(id, RunStatus.COMPLETED, 1, OptionalLong.empty(), Optional.empty(),
                Optional.empty(), List.of(new TraceSpan(1, 0, TraceSpan.Kind.RUN, 0, 0,
                        TraceSpan.Outcome.OK, 2, 3, Map.of())));
        var traces = new EncodedTraceStore() {
            @Override protected void write(SessionKey owner, String runId, String json) {
                assertSame(key, owner);
                assertEquals(id.toString(), runId);
                batches.add(json);
            }

            @Override protected Optional<String> read(SessionKey owner, String runId) {
                assertSame(key, owner);
                assertNotNull(runId);
                return batches.stream().findFirst();
            }
        };
        traces.save(key, null);
        assertTrue(traces.find(key, null).isEmpty());
        assertTrue(traces.find(key, id).isEmpty());
        assertThrows(NullPointerException.class, () -> traces.save(null, trace));
        assertThrows(NullPointerException.class, () -> traces.find(null, id));
        traces.save(key, trace);
        assertEquals(List.of(TraceCodec.encode(trace)), batches);
        assertEquals(trace, traces.find(key, id).orElseThrow());
        assertThrows(IllegalArgumentException.class, () -> traces.find(key, RunId.create()));
    }
}
