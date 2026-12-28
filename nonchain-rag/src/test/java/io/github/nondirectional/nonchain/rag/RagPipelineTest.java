package io.github.nondirectional.nonchain.rag;

import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.RerankModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class RagPipelineTest {
    private record RankingInput(String query, List<String> texts, int limit) {}

    private final KnowledgeScope scope = new KnowledgeScope("tenant", "manual");
    private final InMemoryKnowledgeStore.Database database = new InMemoryKnowledgeStore.Database();
    private final AtomicInteger embedded = new AtomicInteger();
    private final KnowledgeIndex index = create(scope);
    private final RagModel model = new RagModel(input -> ModelResponse.text("在前台登记"));

    private KnowledgeIndex create(KnowledgeScope view) {
        return KnowledgeIndex.builder().store(database.open(view)).embeddings((texts, token) -> {
            embedded.addAndGet(texts.size());
            return texts.stream().map(t -> Embedding.of(1, 0)).toList();
        }).build();
    }

    @Test
    void usesTheRerankedWindowAndCitesOnlyTheSourcesActuallySupplied() {
        var refs = index.upsert("guide", "1", List.of("policy a", "policy b", "policy c", "policy d", "policy e"));
        var calls = new AtomicInteger();
        var scored = new AtomicReference<RankingInput>();
        var reranker = Reranker.of((query, texts, limit) -> {
            calls.incrementAndGet();
            scored.set(new RankingInput(query, texts, limit));
            return List.of(new RerankModel.Score(3, 1), new RerankModel.Score(0, .9),
                    new RerankModel.Score(1, .8), new RerankModel.Score(2, .7));
        });
        var pipeline = RagPipeline.builder().retriever(index.retriever()).candidateCount(4)
                .vectorWindow(6).keywordWindow(5).reranker(reranker).topK(3).build();
        var result = pipeline.answer(model, "  policy ");
        assertEquals(1, calls.get());
        assertEquals(new RankingInput("policy", List.of("policy a", "policy b", "policy c", "policy d"), 4),
                scored.get());
        assertEquals(RagAnswer.Status.ANSWERED, result.status());
        assertEquals("在前台登记", result.text());
        assertEquals(List.of(refs.get(3), refs.get(0), refs.get(1)), result.sources());
        assertEquals(6, embedded.get());
        assertEquals(1, model.requests.size());
        var messages = model.requests.getFirst().messages();
        assertEquals("policy", messages.getLast().text());
        assertEquals(5, messages.size());
        assertTrue(messages.get(1).text().endsWith("policy d"));
        assertTrue(messages.get(2).text().endsWith("policy a"));
        assertTrue(messages.get(3).text().endsWith("policy b"));
    }

    @Test
    void defaultWindowsExpandToFitLargeCandidateCountsAndTheBuiltPipelineIsStable() {
        index.upsert("guide", "1", IntStream.range(0, 64).mapToObj(i -> "p" + i).toList());
        var scoredLimit = new AtomicInteger();
        var draft = RagPipeline.builder().retriever(index.retriever()).candidateCount(60)
                .reranker(Reranker.of((q, texts, n) -> {
                    scoredLimit.set(n);
                    return IntStream.range(0, texts.size()).mapToObj(i -> new RerankModel.Score(i, texts.size() - i))
                            .toList();
                })).topK(5);
        var pipeline = draft.build();
        draft.candidateCount(2).topK(1);
        var result = pipeline.answer(model, "p");
        assertEquals(60, scoredLimit.get());
        assertEquals(5, result.sources().size());
    }

    @Test
    void sameTextPreservesSeparateVersionsAndPositions() {
        var v1 = index.upsert("guide", "1", List.of("policy", "policy"));
        var v2 = index.upsert("guide", "2", List.of("policy"));
        var pipeline = RagPipeline.builder().retriever(index.retriever()).build();
        var result = pipeline.answer(model, "policy");
        assertEquals(List.of(v1.get(0), v1.get(1), v2.getFirst()), result.sources());
        assertEquals(1, model.requests.size());
    }

    @Test
    void noResultsFromOtherScopesNoCallsToTheAnswerModel() {
        var pipeline = RagPipeline.builder().retriever(index.retriever())
                .reranker(Reranker.of((q, texts, n) -> fail("empty candidates"))).build();
        var noMatch = new RagAnswer(RagAnswer.Status.NO_MATCH, "", List.of());
        assertEquals(noMatch, pipeline.answer(model, "visitor"));
        create(new KnowledgeScope("tenant", "other")).upsert("guide", "1", List.of("visitor secret"));
        create(new KnowledgeScope("other", "manual")).upsert("guide", "1", List.of("visitor secret"));
        assertEquals(noMatch, pipeline.answer(model, "visitor"));
        index.upsert("guide", "1", List.of("public"));
        assertEquals(noMatch, pipeline.answerQuery(model, SearchQuery.builder().text("visitor").build()));
        assertEquals(noMatch, pipeline.answerQuery(model, SearchQuery.builder().text("public")
                .vector(1, 0).knowledgeBaseIds(List.of("other")).build()));
        assertTrue(model.requests.isEmpty());
    }

    @Test
    void emptyRerankedSetDoesNotFallBackToUnfilteredMatches() {
        index.upsert("guide", "1", List.of("unrelated"));
        var calls = new AtomicInteger();
        var pipeline = RagPipeline.builder().retriever(index.retriever()).reranker(Reranker.of((q, t, n) -> {
            calls.incrementAndGet();
            return List.of();
        })).build();
        var result = pipeline.answer(model, "visitor");
        assertEquals(new RagAnswer(RagAnswer.Status.NO_MATCH, "", List.of()), result);
        assertEquals(1, calls.get());
        assertTrue(model.requests.isEmpty());
    }

    @Test
    void explicitQueriesRespectAllRestrictionsWithoutEmbeddingAgain() {
        var refs = index.upsert("guide", "1", List.of("visitor A", "visitor B"));
        var pipeline = RagPipeline.builder().retriever(index.retriever()).fusion(Fusion.defaults()).build();
        var query = SearchQuery.builder().text(" visitor ").chunkIds(List.of(refs.getLast().id()));
        for (var input : List.of(query.build(), query.vector(1, 0).build())) {
            assertEquals(List.of(refs.getLast()), pipeline.answerQuery(model, input).sources());
        }
        assertEquals(2, embedded.get());
        assertEquals(2, model.requests.size());
    }

    @Test
    void validatesWindowsAndInputsBeforeCallingServices() {
        var draft = RagPipeline.builder().retriever(index.retriever());
        assertThrows(NullPointerException.class, () -> RagPipeline.builder().build());
        assertThrows(IllegalArgumentException.class, () -> draft.topK(0).build());
        assertThrows(IllegalArgumentException.class, () -> draft.topK(4).candidateCount(3).build());
        assertThrows(IllegalArgumentException.class, () -> draft.candidateCount(5).vectorWindow(4).build());
        assertThrows(IllegalArgumentException.class, () -> draft.vectorWindow(5).keywordWindow(0).build());
        var pipeline = draft.keywordWindow(5).build();
        assertThrows(NullPointerException.class, () -> pipeline.answer(null, "q"));
        assertThrows(IllegalArgumentException.class, () -> pipeline.answer(model, "  "));
        assertThrows(IllegalArgumentException.class, () -> pipeline.answer(model, "\uD800"));
        var vector = SearchQuery.builder().vector(1, 0).build();
        assertThrows(IllegalArgumentException.class, () -> pipeline.answerQuery(model, vector));
        assertEquals(0, embedded.get());
        assertTrue(model.requests.isEmpty());
    }
}
