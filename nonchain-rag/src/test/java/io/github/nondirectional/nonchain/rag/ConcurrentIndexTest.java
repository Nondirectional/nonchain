package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.model.EmbeddingModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ConcurrentIndexTest {
    private final KnowledgeScope scope = new KnowledgeScope("tenant", "kb");
    private final DocumentVersion key = new DocumentVersion(scope, "doc", "v1");
    private final InMemoryKnowledgeStore store = new InMemoryKnowledgeStore(scope);

    private KnowledgeIndex index(EmbeddingModel model) {
        return KnowledgeIndex.builder().store(store).embeddings(model).batchSize(1).build();
    }

    private static void arrive(CyclicBarrier barrier) {
        try {
            barrier.await(10, TimeUnit.SECONDS);
        } catch (Exception e) {
            throw new AssertionError(e);
        }
    }

    @Test
    void simultaneousRetriesPublishExactlyOneWholeVectorSequence() throws Exception {
        int writers = 6;
        var barrier = new CyclicBarrier(writers);
        var input = List.of("first", "second", "last");
        var calls = new AtomicInteger();
        var attempts = new ArrayList<Future<List<ChunkRef>>>();
        try (var pool = Executors.newFixedThreadPool(writers)) {
            for (int i = 1; i <= writers; i++) {
                int id = i;
                var index = index((texts, token) -> {
                    calls.incrementAndGet();
                    arrive(barrier);
                    return List.of(Embedding.of(id, input.indexOf(texts.getFirst())));
                });
                attempts.add(pool.submit(() -> index.upsert("doc", "v1", input)));
            }
            var refs = List.of(new ChunkRef(key, 0), new ChunkRef(key, 1), new ChunkRef(key, 2));
            for (var attempt : attempts) {
                assertEquals(refs, attempt.get(15, TimeUnit.SECONDS));
            }
        }
        assertEquals(writers * input.size(), calls.get());
        var chunks = store.find(key).orElseThrow().chunks();
        float winner = chunks.getFirst().embedding().value(0);
        assertTrue(winner >= 1 && winner <= writers);
        assertEquals(input.size(), chunks.size());
        for (int i = 0; i < input.size(); i++) {
            assertEquals(Embedding.of(winner, i), chunks.get(i).embedding());
        }
    }

    @Test
    void concurrentDifferentContentGivesExactlyOneConflict() throws Exception {
        var barrier = new CyclicBarrier(2);
        var index = index((texts, token) -> {
            arrive(barrier);
            return List.of(Embedding.of(1));
        });
        var winners = new ArrayList<String>();
        try (var pool = Executors.newFixedThreadPool(2)) {
            var attempts = new ArrayList<Future<String>>();
            for (String input : List.of("one", "another")) {
                attempts.add(pool.submit(() -> {
                    try {
                        index.upsert("doc", "v1", List.of(input));
                        return input;
                    } catch (VersionConflictException expected) {
                        return null;
                    }
                }));
            }
            for (var attempt : attempts) {
                var winner = attempt.get(15, TimeUnit.SECONDS);
                if (winner != null) {
                    winners.add(winner);
                }
            }
        }
        assertEquals(List.of(store.find(key).orElseThrow().chunks().getFirst().entry().text()), winners);
    }

    @Test
    void readersCannotSeeFirstBatchWhileSecondBatchIsBlocked() throws Exception {
        var started = new CountDownLatch(1);
        var proceed = new CountDownLatch(1);
        var index = index((texts, token) -> {
            if (texts.getFirst().equals("b")) {
                started.countDown();
                try {
                    assertTrue(proceed.await(10, TimeUnit.SECONDS));
                } catch (InterruptedException e) {
                    throw new AssertionError(e);
                }
            }
            return List.of(Embedding.of(1));
        });
        try (var pool = Executors.newSingleThreadExecutor()) {
            var writer = pool.submit(() -> index.upsert("doc", "v1", List.of("a", "b")));
            try {
                assertTrue(started.await(10, TimeUnit.SECONDS));
                assertTrue(store.find(key).isEmpty());
            } finally {
                proceed.countDown();
            }
            assertEquals(2, writer.get(15, TimeUnit.SECONDS).size());
            assertEquals(2, store.find(key).orElseThrow().chunks().size());
        }
    }
}
