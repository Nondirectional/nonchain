package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.model.EmbeddingModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class KnowledgeIndexTest {
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "base");
    private final DocumentVersion key = new DocumentVersion(scope, "doc", "1");
    private final InMemoryKnowledgeStore store = new InMemoryKnowledgeStore(scope);
    private final AtomicInteger writes = new AtomicInteger();
    private final Embedding one = Embedding.of(1);
    private final EmbeddingModel echo = (texts, token) -> texts.stream().map(t -> Embedding.of(t.length())).toList();

    private class CountingStore implements KnowledgeStore {
        public KnowledgeScope scope() { return scope; }
        public Optional<IndexedDocument> find(DocumentVersion version) { return store.find(version); }

        public IndexedDocument putIfAbsent(IndexedDocument document) {
            writes.incrementAndGet();
            return store.putIfAbsent(document);
        }
    }

    private KnowledgeIndex index(EmbeddingModel model) {
        return KnowledgeIndex.builder().store(new CountingStore()).embeddings(model).batchSize(2).build();
    }

    @Test
    void preservesOrderAndSnapshotsInputBeforeTheFirstBatch() {
        var input = new ArrayList<>(List.of("alpha", "b", "b", "charlie", "last"));
        var batches = new ArrayList<List<String>>();
        var index = index((texts, token) -> {
            batches.add(texts);
            input.clear();
            assertThrows(UnsupportedOperationException.class, () -> texts.set(0, "change"));
            assertTrue(store.find(key).isEmpty());
            assertEquals(0, writes.get());
            return echo.embedAll(texts);
        });
        var refs = index.upsert("doc", "1", input);
        assertEquals(List.of(List.of("alpha", "b"), List.of("b", "charlie"), List.of("last")), batches);
        assertThrows(UnsupportedOperationException.class, () -> refs.removeFirst());
        var chunks = store.find(key).orElseThrow().chunks();
        assertEquals(5, refs.size());
        for (int i = 0; i < refs.size(); i++) {
            assertEquals(new ChunkRef(key, i), refs.get(i));
            assertEquals(refs.get(i), chunks.get(i).ref());
            assertEquals(batches.get(i / 2).get(i % 2), chunks.get(i).entry().text());
            assertEquals(Embedding.of(chunks.get(i).entry().text().length()), chunks.get(i).embedding());
        }
        assertEquals(1, writes.get());
    }

    @Test
    void snapshotsEntriesBeforeCallingStorageAndKeepsOriginalFields() {
        var first = new IndexEntry("a", Map.of("page", 1));
        var second = new IndexEntry("a", Map.of("page", 2));
        var input = new ArrayList<>(List.of(first, second));
        var adapter = new CountingStore() {
            @Override
            public Optional<IndexedDocument> find(DocumentVersion version) {
                input.clear();
                return super.find(version);
            }
        };
        var index = KnowledgeIndex.builder().store(adapter).embeddings(echo).build();
        var refs = index.upsertEntries("doc", "1", input);
        assertEquals(List.of(new ChunkRef(key, 0), new ChunkRef(key, 1)), refs);
        assertEquals(List.of(first, second), store.find(key).orElseThrow().chunks().stream()
                .map(IndexedChunk::entry).toList());
        assertEquals(refs, index.upsertEntries("doc", "1", List.of(first, second)));
        assertThrows(VersionConflictException.class,
                () -> index.upsertEntries("doc", "1", List.of(second, first)));
        assertThrows(VersionConflictException.class, () -> index.upsert("doc", "1", List.of("a", "a")));
        assertEquals(1, writes.get());
    }

    @Test
    void sameVersionIsIdempotentAndConflictDoesNotExposeInput() {
        var calls = new AtomicInteger();
        var index = index((texts, token) -> {
            calls.incrementAndGet();
            return echo.embedAll(texts);
        });
        var input = List.of("private", "private", "final");
        var result = index.upsert("doc", "1", input);
        assertEquals(result, index.upsert("doc", "1", input));
        assertEquals(2, calls.get());
        for (var changed : List.of(List.of("private"), List.of("final", "private", "private"),
                List.of("private", "other", "final"), List.<String>of())) {
            var exception = assertThrows(VersionConflictException.class, () -> index.upsert("doc", "1", changed));
            assertFalse(exception.getMessage().contains("private"));
        }
        assertEquals(2, calls.get());
        assertEquals(1, writes.get());
        assertNotEquals(result, index.upsert("doc", "2", input));
        assertNotEquals(result, index.upsert("other", "1", input));
        assertEquals(3, writes.get());
    }

    @Test
    void invalidAndEmptyInputNeverReachTheModelOrWriter() {
        var index = index((texts, token) -> fail("unexpected call"));
        assertEquals(List.of(), index.upsert("doc", "1", List.of()));
        assertThrows(IllegalArgumentException.class, () -> index.upsert("doc", " ", List.of()));
        assertThrows(IllegalArgumentException.class, () -> index.upsert("doc", "1", List.of("a", "b", " ")));
        assertThrows(NullPointerException.class, () -> index.upsert("doc", "1", Arrays.asList("a", null)));
        assertThrows(NullPointerException.class, () -> index.upsertEntries("doc", "1",
                Arrays.asList(new IndexEntry("a"), null)));
        assertEquals(0, writes.get());
        assertTrue(store.find(key).isEmpty());
    }

    @Test
    void invalidResponsesDoNotPublishAnyBatchAndAllowRetry() {
        var input = List.of("one", "two", "three", "four");
        List<List<Embedding>> malformed = Arrays.asList(null, List.of(), List.of(one), List.of(one, one, one),
                Arrays.asList(one, null), List.of(one, Embedding.of(-0.0f)), List.of(one, Embedding.of(1, 1)),
                List.of(Embedding.of(1, 1), Embedding.of(1, 1)));
        for (var invalid : malformed) {
            var index = index((texts, token) -> texts.getFirst().equals("one") ? List.of(one, one) : invalid);
            assertThrows(IllegalStateException.class, () -> index.upsert("doc", "1", input));
            assertEquals(0, writes.get());
            assertTrue(store.find(key).isEmpty());
        }
        RuntimeException outage = new RuntimeException("model unavailable");
        var index = index((texts, token) -> {
            if (texts.getFirst().equals("three")) {
                throw outage;
            }
            return List.of(one, one);
        });
        assertSame(outage, assertThrows(RuntimeException.class, () -> index.upsert("doc", "1", input)));
        assertEquals(0, writes.get());
        assertEquals(4, index(echo).upsert("doc", "1", input).size());
        assertEquals(1, writes.get());
    }

    @Test
    void distinguishesPreCommitFailureFromLostAcknowledgementOnRetry() {
        var calls = new AtomicInteger();
        var fault = new RuntimeException("store unavailable");
        var adapter = new CountingStore() {
            private boolean before = true;

            @Override
            public IndexedDocument putIfAbsent(IndexedDocument document) {
                if (!before) {
                    super.putIfAbsent(document);
                }
                before = false;
                throw fault;
            }
        };
        var index = KnowledgeIndex.builder().store(adapter).embeddings((texts, token) -> {
            calls.incrementAndGet();
            return echo.embedAll(texts);
        }).build();
        var input = List.of("a");
        assertSame(fault, assertThrows(RuntimeException.class, () -> index.upsert("doc", "1", input)));
        assertTrue(store.find(key).isEmpty());
        assertSame(fault, assertThrows(RuntimeException.class, () -> index.upsert("doc", "1", input)));
        assertTrue(store.find(key).isPresent());
        assertEquals(List.of(new ChunkRef(key, 0)), index.upsert("doc", "1", input));
        assertEquals(2, calls.get());
        assertEquals(1, writes.get());
    }

    @Test
    void validatesKeysAndContentReturnedByAdaptersOnReadAndWrite() {
        for (var wrong : List.of(new DocumentVersion(new KnowledgeScope("other", "base"), "doc", "1"),
                new DocumentVersion(scope, "doc", "2"), new DocumentVersion(scope, "other", "1"), key)) {
            var entry = new IndexEntry(wrong.equals(key) ? "other" : "same");
            var result = new IndexedDocument(wrong, List.of(new IndexedChunk(new ChunkRef(wrong, 0), entry, one)));
            for (boolean present : List.of(true, false)) {
                var adapter = new CountingStore() {
                    public Optional<IndexedDocument> find(DocumentVersion version) {
                        return present ? Optional.of(result) : Optional.empty();
                    }

                    public IndexedDocument putIfAbsent(IndexedDocument document) {
                        assertFalse(present);
                        return result;
                    }
                };
                var index = KnowledgeIndex.builder().store(adapter).embeddings(echo).build();
                if (wrong.equals(key)) {
                    assertThrowsExactly(VersionConflictException.class, () -> index.upsert("doc", "1", List.of("same")));
                } else {
                    assertThrowsExactly(IllegalStateException.class, () -> index.upsert("doc", "1", List.of("same")));
                }
            }
        }
    }

    @Test
    void validatesBuilderAndAllowsLargeBatchLimits() {
        assertThrows(NullPointerException.class, () -> KnowledgeIndex.builder().store(store).build());
        assertThrows(NullPointerException.class, () -> KnowledgeIndex.builder().embeddings(echo).build());
        for (int limit : List.of(0, -1)) {
            assertThrows(IllegalArgumentException.class, () ->
                    KnowledgeIndex.builder().store(store).embeddings(echo).batchSize(limit).build());
        }
        var builder = KnowledgeIndex.builder().store(store).embeddings(echo).batchSize(Integer.MAX_VALUE);
        var index = builder.build();
        builder.store(new InMemoryKnowledgeStore(new KnowledgeScope("other", "base")))
                .embeddings((texts, token) -> fail("mutated builder"));
        assertEquals(2, index.upsert("doc", "1", List.of("a", "b")).size());
        assertEquals(2, store.find(key).orElseThrow().chunks().size());
    }
}
