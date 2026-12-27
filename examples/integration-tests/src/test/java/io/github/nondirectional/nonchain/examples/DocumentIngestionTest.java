package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.document.CleanerPipeline;
import io.github.nondirectional.nonchain.document.DocumentSource;
import io.github.nondirectional.nonchain.document.RecursiveCharacterSplitter;
import io.github.nondirectional.nonchain.document.TextParser;
import io.github.nondirectional.nonchain.document.TextSplitter;
import io.github.nondirectional.nonchain.document.UnicodeNormalizer;
import io.github.nondirectional.nonchain.document.WhitespaceNormalizer;
import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.rag.ChunkRef;
import io.github.nondirectional.nonchain.rag.DocumentVersion;
import io.github.nondirectional.nonchain.rag.InMemoryKnowledgeStore;
import io.github.nondirectional.nonchain.rag.IndexEntry;
import io.github.nondirectional.nonchain.rag.KnowledgeIndex;
import io.github.nondirectional.nonchain.rag.KnowledgeScope;
import org.junit.jupiter.api.Test;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

import static org.junit.jupiter.api.Assertions.*;

class DocumentIngestionTest {
    private final KnowledgeScope scope = new KnowledgeScope("acme", "policies");
    private final InMemoryKnowledgeStore store = new InMemoryKnowledgeStore(scope);
    private final DocumentVersion key = new DocumentVersion(scope, "handbook", "v1");
    private final List<String> embedded = new ArrayList<>();
    private final KnowledgeIndex index = KnowledgeIndex.builder().embeddings((texts, cancellation) -> {
        embedded.addAll(texts);
        return texts.stream().map(t -> Embedding.of(t.length(), t.codePointAt(0))).toList();
    }).store(store).build();

    @Test
    void importingScenarioTenTwiceKeepsTheFirstParagraphAtZero() throws Exception {
        byte[] bytes = "访客须在前台登记\n\n离开时归还证件\n\n访客须在前台登记".getBytes(StandardCharsets.UTF_8);
        var document = TextParser.utf8().parse(bytes);
        List<String> chunks = TextSplitter.paragraphs().split(document.cleanText());
        var first = index.upsert("handbook", "v1", chunks);
        var again = index.upsert("handbook", "v1", chunks);
        assertEquals(List.of("访客须在前台登记", "离开时归还证件", "访客须在前台登记"), chunks);
        assertEquals(chunks, embedded);
        assertEquals(first, again);
        assertEquals(chunks.size(), store.find(key).orElseThrow().chunks().size());
        assertEquals(new ChunkRef(key, 0), first.getFirst());
        assertEquals(new ChunkRef(key, 2), first.getLast());
    }

    @Test
    void eachEmbeddingTracesBackToTheOriginalUncleanedSource() throws Exception {
        String original = "\uFEFF  １号　　前台\r\n\r\n   访客    登记\r\n\r\n携带证件";
        var source = DocumentSource.of(original.getBytes(StandardCharsets.UTF_8), "规则.txt", Map.of("edition", 2));
        var document = TextParser.utf8().read(source);
        var cleaned = CleanerPipeline.of(new UnicodeNormalizer(), new WhitespaceNormalizer()).clean(document);
        var pieces = RecursiveCharacterSplitter.builder().chunkSize(256).chunkOverlap(0).build().split(cleaned);
        var entries = pieces.stream().map(c -> new IndexEntry(c.content(), c.metadata())).toList();
        var refs = index.upsertEntries("handbook", "v1", entries);
        assertEquals(refs, index.upsertEntries("handbook", "v1", entries));
        assertEquals(List.of("1号 前台", "访客 登记", "携带证件"), embedded);
        var chunks = store.find(key).orElseThrow().chunks();
        var starts = List.of("１号", "访客", "携带");
        assertEquals(3, chunks.size());
        for (int i = 0; i < chunks.size(); i++) {
            var chunk = chunks.get(i);
            var text = embedded.get(i);
            assertEquals(refs.get(i), chunk.ref());
            assertEquals(new ChunkRef(key, i), chunk.ref());
            assertEquals(text, chunk.entry().text());
            assertEquals(Embedding.of(text.length(), text.codePointAt(0)), chunk.embedding());
            var metadata = chunk.entry().metadata();
            assertEquals("规则.txt", metadata.get("fileName"));
            assertEquals(2, metadata.get("edition"));
            assertEquals(i * 2 + 1, metadata.get("line"));
            assertEquals(original.indexOf(starts.get(i)), metadata.get("charOffset"));
            assertEquals(i, metadata.get("chunkIndex"));
        }
    }
}
