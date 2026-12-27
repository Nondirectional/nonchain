package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.document.TextParser;
import io.github.nondirectional.nonchain.document.TextSplitter;
import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.model.EmbeddingModel;
import io.github.nondirectional.nonchain.model.RerankModel;
import io.github.nondirectional.nonchain.openai.OpenAICompatibleModel;
import io.github.nondirectional.nonchain.rag.InMemoryKnowledgeStore;
import io.github.nondirectional.nonchain.rag.IndexEntry;
import io.github.nondirectional.nonchain.rag.KnowledgeIndex;
import io.github.nondirectional.nonchain.rag.KnowledgeScope;
import io.github.nondirectional.nonchain.rag.RagAnswer;
import io.github.nondirectional.nonchain.rag.RagException;
import io.github.nondirectional.nonchain.rag.RagPipeline;
import io.github.nondirectional.nonchain.rag.Reranker;
import io.github.nondirectional.nonchain.rag.SearchQuery;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class CitedAnswerTest {
    private static final String QUESTION = "访客在哪里登记？";
    private static final String FIRST = "访客须在前台登记";
    private final KnowledgeScope scope = new KnowledgeScope("secret-tenant", "secret-library");
    private final InMemoryKnowledgeStore.Database database = new InMemoryKnowledgeStore.Database();
    private final InMemoryKnowledgeStore store = database.open(scope);
    private final AtomicInteger observed = new AtomicInteger();
    private final EmbeddingModel embeddings = (texts, token) -> texts.stream().map(t -> Embedding.of(1, 0)).toList();

    private OpenAICompatibleModel model(ChatEndpoint endpoint) {
        return OpenAICompatibleModel.builder().apiKey("fixture").endpoint(endpoint.url()).model("chat")
                .onRequest(request -> observed.incrementAndGet())
                .onResponse(response -> observed.incrementAndGet()).build();
    }

    @Test
    void scenarioTenReadsTheFirstParagraphFromTheCitedVersion() throws Exception {
        byte[] bytes = (FIRST + "\n\n离开时归还证件\n\nsecret-skipped").getBytes(StandardCharsets.UTF_8);
        var document = TextParser.utf8().parse(bytes);
        List<String> chunks = TextSplitter.paragraphs().split(document.cleanText());
        var index = KnowledgeIndex.builder().embeddings(embeddings).store(store).build();
        var first = index.upsert("handbook", "v1", chunks);
        assertEquals(first, index.upsert("handbook", "v1", chunks));
        var reranks = new AtomicInteger();
        var reranker = Reranker.of((q, candidates, count) -> {
            reranks.incrementAndGet();
            assertEquals(QUESTION, q);
            assertTrue(count <= 10);
            assertEquals(3, candidates.size());
            return List.of(new RerankModel.Score(candidates.indexOf(FIRST), 1.0));
        });
        var rag = RagPipeline.builder().retriever(index.retriever())
                .candidateCount(10).reranker(reranker).topK(3).build();
        try (var server = new ChatEndpoint(false, "在前台登记"); var chat = model(server)) {
            var answer = rag.answer(chat, QUESTION);
            assertEquals(RagAnswer.Status.ANSWERED, answer.status());
            assertEquals("在前台登记", answer.text());
            assertEquals(1, reranks.get());
            assertEquals(List.of(first.getFirst()), answer.sources());
            var source = answer.sources().getFirst();
            assertEquals("handbook", source.documentId());
            assertEquals("v1", source.version());
            assertEquals(0, source.chunkIndex());
            var saved = store.find(source.document()).orElseThrow().chunks();
            assertEquals(chunks.size(), saved.size());
            assertEquals(FIRST, saved.get(source.chunkIndex()).entry().text());
            assertEquals(0, observed.get());
            assertEquals(1, server.requests().size());
            var body = server.requests().getFirst();
            assertFalse(body.has("tools"));
            var messages = body.path("messages");
            assertEquals(3, messages.size());
            assertEquals("system", messages.get(0).path("role").asText());
            assertEquals("user", messages.get(1).path("role").asText());
            assertEquals("Passage 1\n" + FIRST, messages.get(1).path("content").asText());
            assertEquals(QUESTION, messages.get(2).path("content").asText());
            for (String privateValue : List.of("secret-", "handbook", "v1", "归还", source.id())) {
                assertFalse(body.toString().contains(privateValue));
            }
        }
    }

    @Test
    void noMatchInThisLibraryDoesNotReachTheEndpoint() throws Exception {
        var another = database.open(new KnowledgeScope("secret-tenant", "other-library"));
        KnowledgeIndex.builder().store(another).embeddings(embeddings).build()
                .upsert("handbook", "v1", List.of(FIRST));
        var index = KnowledgeIndex.builder().store(store).embeddings(embeddings).build();
        var rag = RagPipeline.builder().retriever(index.retriever()).build();
        try (var server = new ChatEndpoint(false); var chat = model(server)) {
            var empty = new RagAnswer(RagAnswer.Status.NO_MATCH, "", List.of());
            assertEquals(empty, rag.answer(chat, QUESTION));
            index.upsert("handbook", "v1", List.of("关灯"));
            assertEquals(empty, rag.answerQuery(chat, SearchQuery.builder().text(QUESTION).build()));
            assertTrue(server.requests().isEmpty());
            assertEquals(0, observed.get());
        }
    }

    @Test
    void rejectedPrivateRequestCannotLeakThroughAdapterCallbacksOrPublicErrors() throws Exception {
        var index = KnowledgeIndex.builder().store(store).embeddings(embeddings).build();
        index.upsertEntries("secret-id", "secret-version", List.of(new IndexEntry(
                "secret-reference", Map.of("private-label", "secret-hidden"))));
        var rag = RagPipeline.builder().retriever(index.retriever()).build();
        try (var server = new ChatEndpoint(true); var chat = model(server)) {
            var failure = assertThrows(RagException.class, () -> rag.answer(chat, "secret-input"));
            assertEquals(RagException.Reason.GENERATION, failure.reason());
            assertFalse(failure.toString().contains("secret"));
            assertNull(failure.getCause());
            assertEquals(0, failure.getSuppressed().length);
            assertEquals(0, observed.get());
            assertEquals(1, server.requests().size());
            String request = server.requests().getFirst().toString();
            assertTrue(request.contains("secret-input"));
            assertTrue(request.contains("secret-reference"));
            for (String forbidden : List.of("private-label", "secret-tenant", "secret-id", "secret-version",
                    "secret-library", "secret-hidden")) {
                assertFalse(request.contains(forbidden));
            }
        }
    }
}
