package io.github.nondirectional.nonchain.rag;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;

import static io.github.nondirectional.nonchain.rag.RetrievalDiagnostics.FusionLocation.CLIENT;
import static org.junit.jupiter.api.Assertions.*;

class RetrievalDiagnosticsTest {
    private final RetrievalWindows defaults = RetrievalWindows.defaults();
    private final ChunkRef ref = new ChunkRef(new DocumentVersion(new KnowledgeScope("secret tenant", "secret base"),
            "secret doc", "v1"), 0);
    private final List<SearchResult> hits = List.of(new SearchResult(ref,
            new IndexEntry("secret paragraph", Map.of("secret key", "secret field")), 1));
    private final List<RetrievalDiagnostics> events = new ArrayList<>();

    private RetrievalDiagnostics sample(List<String> filters, List<String> lanes, long ms) {
        return new RetrievalDiagnostics(defaults, CLIENT, 2, 3, 4, 1, ms, filters, lanes);
    }

    private RetrievalDiagnostics sample() {
        return sample(List.of("scope"), List.of("vector", "keyword"), 5);
    }

    @Test
    void minimalDiagnostics() {
        var data = new RetrievalDiagnostics(defaults, CLIENT, 0, 0, 0, 0, 0, List.of("scope"), List.of());
        assertEquals(defaults, data.windows());
        assertEquals(0, data.returnedCount());
        assertTrue(data.matchedRetrievers().isEmpty());
    }

    @Test
    void rejectsInvalidResultCount() {
        for (int bad : new int[] { 0, -5 }) {
            assertThrows(IllegalArgumentException.class, () -> new RetrievalWindows(50, 50, 10, bad));
        }
        for (int bad : new int[] { -1, 4 }) {
            assertThrows(IllegalArgumentException.class, () ->
                    new RetrievalDiagnostics(defaults, CLIENT, 3, 3, 5, bad, 0, List.of(), List.of()));
        }
    }

    @Test
    void rejectsInvalidRecallWindows() {
        for (int bad : new int[] { 0, -1 }) {
            assertThrows(IllegalArgumentException.class, () -> new RetrievalWindows(bad, 50, 10, 3));
            assertThrows(IllegalArgumentException.class, () -> new RetrievalWindows(50, bad, 10, 3));
        }
        assertThrows(IllegalArgumentException.class, () ->
                new RetrievalDiagnostics(defaults, CLIENT, 51, 0, 2, 1, 0, List.of(), List.of()));
    }

    @Test
    void rejectsInvalidCandidateCount() {
        for (int bad : new int[] { 0, -10 }) {
            assertThrows(IllegalArgumentException.class, () -> new RetrievalWindows(50, 50, bad, 3));
        }
        for (int bad : new int[] { -1, 1, 6, 11 }) {
            assertThrows(IllegalArgumentException.class, () ->
                    new RetrievalDiagnostics(defaults, CLIENT, 3, 2, bad, 2, 0, List.of(), List.of()));
        }
    }

    @Test
    void validatesElapsedTime() {
        assertEquals(0, sample(List.of(), List.of(), 0).tookMs());
        assertThrows(IllegalArgumentException.class, () -> sample(List.of(), List.of(), -1));
    }

    @Test
    void keepsWindowsCountsAndFusionLocation() {
        var data = sample();
        assertEquals(50, data.windows().vectorWindow());
        assertEquals(50, data.windows().keywordWindow());
        assertEquals(10, data.windows().candidateCount());
        assertEquals(3, data.windows().topK());
        assertEquals(2, data.vectorHits());
        assertEquals(3, data.keywordHits());
        assertEquals(4, data.candidateCount());
        assertEquals(1, data.returnedCount());
        assertEquals(CLIENT, data.fusionLocation());
        assertEquals(5, data.tookMs());
        assertEquals(List.of("scope"), data.filtersApplied());
        assertEquals(List.of("vector", "keyword"), data.matchedRetrievers());
    }

    @Test
    void snapshotsFilterAndLaneNames() {
        var filters = new ArrayList<>(List.of("scope"));
        var lanes = new ArrayList<>(List.of("vector", "keyword"));
        var data = sample(filters, lanes, 5);
        filters.clear();
        lanes.clear();
        assertEquals(sample(), data);
        assertThrows(UnsupportedOperationException.class, () -> data.filtersApplied().clear());
        assertThrows(UnsupportedOperationException.class, () -> data.matchedRetrievers().clear());
    }

    @Test
    void rejectsInvalidNames() {
        var invalid = Arrays.asList("label", null);
        assertThrows(NullPointerException.class, () -> sample(invalid, List.of(), 1));
        assertThrows(NullPointerException.class, () -> sample(List.of(), invalid, 1));
        assertThrows(IllegalArgumentException.class, () -> sample(List.of(" "), List.of(), 1));
        assertThrows(IllegalArgumentException.class, () -> sample(List.of(), List.of(" "), 1));
    }

    @Test
    void independentSnapshotsReplaceNames() {
        var original = sample();
        var next = sample(List.of("metadata"), List.of("vector"), 5);
        assertEquals(List.of("metadata"), next.filtersApplied());
        assertEquals(List.of("vector"), next.matchedRetrievers());
        assertEquals(sample(), original);
    }

    @Test
    void emptyNamesDoNotInheritHistory() {
        var original = sample();
        var next = sample(List.of(), List.of(), 1);
        assertTrue(next.filtersApplied().isEmpty());
        assertTrue(next.matchedRetrievers().isEmpty());
        assertNotEquals(next, original);
    }

    @Test
    void noDiagnosticsByDefault() {
        var response = RetrievalOptions.builder().build().finish(hits, sample());
        assertTrue(response.diagnostics().isEmpty());
    }

    @Test
    void telemetryDoesNotEnableDiagnostics() {
        var response = RetrievalOptions.builder().trace(events::add).build().finish(hits, sample());
        assertTrue(response.diagnostics().isEmpty());
        assertEquals(List.of(sample()), events);
    }

    @Test
    void diagnosticsDoNotRequireTelemetry() {
        var builder = RetrievalOptions.builder().diagnostics(true);
        var options = builder.build();
        builder.trace(events::add).diagnostics(false);
        assertEquals(sample(), options.finish(hits, sample()).diagnostics().orElseThrow());
        assertTrue(events.isEmpty());
    }

    @Test
    void bothChannelsReceiveOnlyMetadata() {
        var options = RetrievalOptions.builder().trace(events::add).diagnostics(true).build();
        var response = options.finish(hits, sample());
        assertEquals(List.of(sample()), events);
        assertEquals(sample(), response.diagnostics().orElseThrow());
        assertFalse(events.toString().contains("secret"));
        assertFalse(response.toString().contains("secret"));
        assertEquals(hits, response.results());
    }

    @Test
    void brokenTraceConsumerCannotChangeBusinessResult() {
        var options = RetrievalOptions.builder().trace(data -> { throw new IllegalStateException(); }).build();
        assertEquals(hits, options.finish(hits, sample()).results());
    }
}
