package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.RerankModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Optional;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class RagConcurrencyTest {
    private final KnowledgeScope scope = new KnowledgeScope("org", "manual");

    @Test
    void simultaneousQuestionsKeepTheirOwnSourcesAndText() throws Exception {
        int count = 12;
        var index = KnowledgeIndex.builder().store(new InMemoryKnowledgeStore(scope))
                .embeddings((texts, token) -> List.of(Embedding.of(1, 0))).build();
        var refs = IntStream.range(0, count)
                .mapToObj(i -> index.upsert("guide" + i, "1", List.of("visitor " + i)).getFirst()).toList();
        var barrier = new CyclicBarrier(count);
        var model = new RagModel(request -> {
            try {
                barrier.await(10, TimeUnit.SECONDS);
            } catch (Exception failure) {
                throw new AssertionError(failure);
            }
            return ModelResponse.text(request.messages().get(1).text());
        });
        var pipeline = RagPipeline.builder().retriever(index.retriever()).build();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var jobs = refs.stream().map(ref -> pool.submit(() -> pipeline.answerQuery(model, SearchQuery.builder()
                    .text("visitor").documentIds(List.of(ref.documentId())).build()))).toList();
            for (int i = 0; i < count; i++) {
                var answer = jobs.get(i).get(15, TimeUnit.SECONDS);
                assertEquals(List.of(refs.get(i)), answer.sources());
                assertEquals("Passage 1\nvisitor " + i, answer.text());
            }
        }
        assertEquals(count, model.requests.size());
    }

    @Test
    void scopeChangesAfterRerankingOrGenerationStopTheAnswer() {
        var bound = new AtomicReference<>(scope);
        var other = new KnowledgeScope("other", "manual");
        var key = new DocumentVersion(scope, "guide", "v1");
        var source = new SearchResult(new ChunkRef(key, 0), new IndexEntry("visitor"), 1);
        var backend = new RecallBackend() {
            @Override public KnowledgeScope scope() { return bound.get(); }
            @Override public Optional<IndexedDocument> find(DocumentVersion document) { return fail(); }
            @Override public IndexedDocument putIfAbsent(IndexedDocument document) { return fail(); }
            @Override
            public Recall recall(SearchQuery query, RetrievalWindows windows) {
                return new Recall(List.of(source), List.of(source));
            }
        };
        var retriever = KnowledgeIndex.builder().store(backend)
                .embeddings((texts, c) -> List.of(Embedding.of(1, 0))).build().retriever();
        var draft = RagPipeline.builder().retriever(retriever);
        var plain = draft.build();
        var ranked = draft.reranker(Reranker.of((q, t, n) -> {
            bound.set(other);
            return List.of(new RerankModel.Score(0, 1));
        })).build();
        var model = new RagModel(request -> {
            bound.set(other);
            return ModelResponse.text("private-body");
        });
        assertThrows(RagException.class, () -> ranked.answer(model, "visitor"));
        assertTrue(model.requests.isEmpty());
        bound.set(scope);
        var discarded = draft.reranker(Reranker.of((q, t, n) -> {
            bound.set(other);
            return List.of();
        })).build();
        var failure = assertThrows(RagException.class, () -> discarded.answer(model, "visitor"));
        assertEquals(RagException.Reason.RETRIEVAL, failure.reason());
        assertTrue(model.requests.isEmpty());
        bound.set(scope);
        assertThrows(RagException.class, () -> plain.answer(model, "visitor"));
        assertEquals(1, model.requests.size());
    }
}
