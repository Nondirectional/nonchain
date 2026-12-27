package io.github.nondirectional.nonchain.examples.rag;

import io.github.nondirectional.nonchain.document.TextParser;
import io.github.nondirectional.nonchain.document.TextSplitter;
import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.rag.*;

import java.nio.charset.CharacterCodingException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;

public final class Handbook {
    private Handbook() {}

    private static final String FIRST = "访客须在前台登记";
    private static final String QUESTION = "访客在哪里登记？";

    record Demo(List<String> chunks, List<ChunkRef> version, List<ChunkRef> retried, int saved,
                List<Integer> candidateCounts, List<String> ranked, RagAnswer answer,
                List<String> resolved, int answerCalls) {}

    static Demo run(boolean emptyLibrary) throws CharacterCodingException {
        var source = new StringBuilder(FIRST);
        for (int i = 1; i <= 11; i++) source.append("\n\n园区附录 ").append(i);
        var parsed = TextParser.utf8().parse(source.toString().getBytes(UTF_8));
        var chunks = TextSplitter.paragraphs().split(parsed.cleanText());

        var database = new InMemoryKnowledgeStore.Database();
        var visitor = database.open(new KnowledgeScope("acme", "visitor"));
        EmbeddingModel embeddings = (texts, token) -> texts.stream()
                .map(t -> t.contains("访客") ? Embedding.of(1, 0) : Embedding.of(0, 1)).toList();
        var index = KnowledgeIndex.builder().store(visitor).embeddings(embeddings).build();
        var version = index.upsert("handbook", "v1", chunks);
        var retried = index.upsert("handbook", "v1", chunks);
        int saved = visitor.find(version.getFirst().document()).orElseThrow().chunks().size();

        // The authenticated host chooses a view before constructing the retriever.
        var view = emptyLibrary ? database.open(new KnowledgeScope("acme", "staff")) : visitor;
        var authorized = KnowledgeIndex.builder().store(view).embeddings(embeddings).build();
        var counts = new ArrayList<Integer>();
        var ranked = new ArrayList<String>();
        var reranker = Reranker.of((query, candidates, limit) -> {
            counts.add(candidates.size());
            var scores = new ArrayList<RerankModel.Score>();
            scores.add(new RerankModel.Score(candidates.indexOf(FIRST), 1.0));
            for (int i = candidates.size() - 1; i >= 0; i--) {
                if (!candidates.get(i).equals(FIRST)) scores.add(new RerankModel.Score(i, i / (double) limit));
            }
            for (var score : scores) ranked.add(candidates.get(score.index()));
            return scores;
        });
        var rag = RagPipeline.builder().retriever(authorized.retriever())
                .candidateCount(10).reranker(reranker).topK(3).build();
        var calls = new AtomicInteger();
        var capabilities = ModelCapabilities.unknown(ModelCapabilities.Feature.PRIVATE_CONTEXT);
        var model = new AbstractChatModel(new ModelConfig("local", capabilities)) {
            @Override
            protected ModelResponse doGenerate(ModelRequest request) {
                request.throwIfCancelled();
                calls.incrementAndGet();
                if (request.privateContext() && request.messages().get(1).text().endsWith(FIRST)) {
                    return ModelResponse.text("在前台登记");
                }
                throw new IllegalStateException("Expected the visitor policy");
            }
        };
        var answer = rag.answer(model, QUESTION);
        var resolved = answer.sources().stream().map(ref ->
                view.find(ref.document()).orElseThrow().chunks().get(ref.chunkIndex()).entry().text()).toList();
        return new Demo(chunks, version, retried, saved, counts, ranked, answer, resolved, calls.get());
    }

    public static void main(String[] args) throws CharacterCodingException {
        var answer = run(false).answer();
        var citation = answer.sources().getFirst();
        System.out.println(answer.text() + " [" + citation.documentId() + " " + citation.version()
                + " #" + citation.chunkIndex() + "]");
        var empty = run(true);
        System.out.println(empty.answer().status() + "，回答模型调用 " + empty.answerCalls() + " 次");
    }
}
