package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.document.CodeBlockElement;
import io.github.nondirectional.nonchain.document.CompositeDocumentSplitter;
import io.github.nondirectional.nonchain.document.RecursiveCharacterSplitter;
import io.github.nondirectional.nonchain.document.DocumentMetadata;
import io.github.nondirectional.nonchain.document.DocumentPosition;
import io.github.nondirectional.nonchain.document.DocumentSplitter;
import io.github.nondirectional.nonchain.document.ElementType;
import io.github.nondirectional.nonchain.document.HeaderDocumentSplitter;
import io.github.nondirectional.nonchain.document.HeadingElement;
import io.github.nondirectional.nonchain.document.ImageElement;
import io.github.nondirectional.nonchain.document.ParsedDocument;
import io.github.nondirectional.nonchain.document.TableElement;
import io.github.nondirectional.nonchain.document.TextChunk;
import io.github.nondirectional.nonchain.document.TextElement;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.CancellationException;

import static org.junit.jupiter.api.Assertions.*;

class ModelDocumentSplitterTest {
    private static final DocumentMetadata SOURCE = new DocumentMetadata("guide.md", "md", null, Map.of("version", "v1"));
    private static final String SINGLE = """
            {"chunks":[{"content":"完整内容。","title":"标题"}]}
            """.strip();

    @Test
    void split_normalText_returnsLlmChunks() {
        var model = ScriptedChatModel.of(ModelResponse.text("""
                {"chunks":[{"content":"第一段内容。","title":"第一段"},{"content":"第二段内容。","title":"第二段"}]}
                """));
        var splitter = new ModelDocumentSplitter(model, 500, 5000);
        var chunks = splitter.split("这是一段测试文本。这是另一段测试文本。");
        assertEquals(List.of("第一段内容。", "第二段内容。"), chunks.stream().map(TextChunk::content).toList());
        assertEquals(List.of("第一段", "第二段"), chunks.stream().map(c -> c.metadata().get("title")).toList());
        assertEquals(List.of(0, 1), chunks.stream().map(c -> c.metadata().get("chunkIndex")).toList());
        assertNotNull(model.calls().getFirst().request().outputSchema());
        assertFalse(chunks.getLast().metadata().containsKey("partOffset"));
        model.assertExhausted();
    }

    @Test
    void split_singleChunk_returnsOneChunk() {
        var model = ScriptedChatModel.of(ModelResponse.text(SINGLE));
        var chunks = new ModelDocumentSplitter(model, 500, 5000).split("简短文本。");
        assertEquals(1, chunks.size());
        assertEquals("完整内容。", chunks.getFirst().content());
    }

    @Test
    void split_atomicElements_passedThroughDirectly() {
        var doc = ParsedDocument.builder(SOURCE)
                .addElement(TextElement.builder("前文。").position(new DocumentPosition(1, 5, 17)).build())
                .addElement(TableElement.builder().headers(List.of("姓名", "城市")).addRow(List.of("张三", "北京")).build())
                .addElement(CodeBlockElement.builder("int x;").language("java").build())
                .addElement(ImageElement.builder(new byte[]{1}, "image/png").fileName("img-1.png").build()).build();
        var model = ScriptedChatModel.of(ModelResponse.text(SINGLE.replace("完整内容。", "前文。")));
        var chunks = new ModelDocumentSplitter(model, 500, 5000).split(doc);
        assertEquals(List.of(ElementType.TEXT, ElementType.TABLE, ElementType.CODE_BLOCK, ElementType.IMAGE),
                chunks.stream().map(TextChunk::elementType).toList());
        assertEquals("前文。", chunks.getFirst().content());
        assertEquals(5, chunks.getFirst().metadata().get("line"));
        assertTrue(chunks.get(1).content().contains("| 姓名 | 城市 |"));
        assertEquals("java", chunks.get(2).metadata().get("language"));
        assertEquals("img-1.png", chunks.getLast().metadata().get("imageRef"));
        for (int i = 0; i < chunks.size(); i++) {
            assertEquals(i, chunks.get(i).metadata().get("chunkIndex"));
            assertEquals("guide.md", chunks.get(i).metadata().get("fileName"));
            assertEquals("v1", chunks.get(i).metadata().get("version"));
        }
        model.assertExhausted();
    }

    @Test
    void split_malformedJson_retriesAndSucceeds() {
        var model = ScriptedChatModel.of(ModelResponse.text("bad"), ModelResponse.text(SINGLE.replace("完整内容。", "重试成功。")));
        var chunks = new ModelDocumentSplitter(model, 500, 5000).split("文本");
        assertEquals(1, chunks.size());
        assertEquals("重试成功。", chunks.getFirst().content());
        model.assertExhausted();
    }

    @Test
    void split_allRetriesFail_usesFallbackSplit() {
        var model = ScriptedChatModel.of(ModelResponse.text("bad"), ModelResponse.text("{\"chunks\":[]}"),
                ModelResponse.text(SINGLE.replace("完整内容。", " ")));
        String input = "这是一段比较长的文本用于测试fallback切分功能是否正常工作。";
        var chunks = new ModelDocumentSplitter(model, 20, 5000).split(input);
        assertTrue(chunks.size() > 1);
        assertEquals(input, String.join("", chunks.stream().map(TextChunk::content).toList()));
        for (var chunk : chunks) {
            assertTrue(chunk.content().length() <= 20);
            assertFalse(chunk.content().isBlank());
            assertFalse(chunk.metadata().containsKey("title"));
        }
        model.assertExhausted();
    }

    @Test
    void split_jsonWithExtraText_retriesAndFallsBack() {
        var model = ScriptedChatModel.of(ModelResponse.text("说明" + SINGLE), ModelResponse.text(SINGLE + "结尾"),
                ModelResponse.text("```json\n" + SINGLE + "\n```"));
        var chunks = new ModelDocumentSplitter(model, 100, 200).split("原文");
        assertEquals(1, chunks.size());
        assertEquals("原文", chunks.getFirst().content());
        assertFalse(chunks.getFirst().metadata().containsKey("title"));
        model.assertExhausted();
    }

    @Test
    void split_longText_splitsIntoMultipleSegments() {
        var reply = ModelResponse.text(SINGLE);
        var model = ScriptedChatModel.of(reply, reply, reply);
        String input = "文本😀".repeat(27);
        var chunks = new ModelDocumentSplitter(model, 30, 30).split(input);
        assertEquals(3, chunks.size());
        var segments = model.calls().stream().map(call -> call.request().messages().getLast().text()).toList();
        assertEquals(input, String.join("", segments));
        assertTrue(segments.stream().allMatch(s -> s.codePointCount(0, s.length()) <= 30));
        assertEquals(List.of(0, 40, 80), chunks.stream().map(c -> c.metadata().get("segmentOffset")).toList());
        model.assertExhausted();
    }

    @Test
    void split_emptyDocument_returnsEmptyList() {
        var model = ScriptedChatModel.of();
        assertTrue(new ModelDocumentSplitter(model, 100, 200).split("").isEmpty());
        model.assertExhausted();
    }

    @Test
    void build_zeroTargetChunkSize_throwsException() {
        assertThrows(IllegalArgumentException.class, () -> new ModelDocumentSplitter(ScriptedChatModel.of(), 0, 50));
    }

    @Test
    void build_segmentSizeSmallerThanTargetChunkSize_throwsException() {
        assertThrows(IllegalArgumentException.class, () -> new ModelDocumentSplitter(ScriptedChatModel.of(), 1000, 500));
    }

    @Test
    void build_nullLlm_throwsException() {
        assertThrows(NullPointerException.class, () -> new ModelDocumentSplitter(null, 50, 500));
    }

    @Test
    void split_oversizedAtomicElement_marksOversized() {
        var model = ScriptedChatModel.of();
        var doc = ParsedDocument.builder(SOURCE).addElement(CodeBlockElement.builder("x".repeat(11)).build()).build();
        var chunks = new ModelDocumentSplitter(model, 10, 50).split(doc);
        assertEquals(1, chunks.size());
        assertEquals(true, chunks.getFirst().metadata().get("oversized"));
        model.assertExhausted();
    }

    @Test
    void split_customPromptTemplate_usedInLlmCall() {
        var model = ScriptedChatModel.of(ModelResponse.text(SINGLE));
        new ModelDocumentSplitter(model, 300, 500, "自定义提示 TARGET_SIZE 测试").split("测试");
        var messages = model.calls().getFirst().request().messages();
        assertEquals(Message.system("自定义提示 300 测试"), messages.getFirst());
        assertEquals(Message.user("测试"), messages.getLast());
    }

    @Test
    void cancellationAndProviderFailureAreNeverRetried() {
        for (var error : List.of(new CancellationException(), new IllegalStateException())) {
            var model = ScriptedChatModel.builder().fail(() -> error).build();
            var splitter = new ModelDocumentSplitter(model, 100, 500);
            assertSame(error, assertThrows(RuntimeException.class, () -> splitter.split("测试")));
            model.assertExhausted();
        }
    }

    @Test
    void generatedTextOnlyKeepsTheAbsoluteSourceSegmentInBothOrders() {
        var reply = ModelResponse.text(SINGLE.replace("完整内容。", "ABCDE"));
        var size = RecursiveCharacterSplitter.builder().chunkSize(4).chunkOverlap(0).build();
        var first = new ModelDocumentSplitter(ScriptedChatModel.of(reply, reply, reply, reply), 2, 2);
        var second = new ModelDocumentSplitter(ScriptedChatModel.of(reply, reply), 4, 4);
        var after = new CompositeDocumentSplitter(size, first).split("abcdefgh");
        var before = new CompositeDocumentSplitter(second, size).split("abcdefgh");
        assertEquals(List.of(0, 2, 4, 6), after.stream().map(c -> c.metadata().get("segmentOffset")).toList());
        assertEquals(List.of(0, 0, 4, 4), before.stream().map(c -> c.metadata().get("segmentOffset")).toList());
        for (var chunks : List.of(after, before)) {
            assertTrue(chunks.stream().allMatch(c -> Boolean.TRUE.equals(c.metadata().get("generated"))));
            assertTrue(chunks.stream().noneMatch(c -> c.metadata().containsKey("partOffset")));
        }
    }

    @Test
    void fallbackOffsetsAreAbsoluteWhenNestedUnderPrimarySplits() {
        var model = ScriptedChatModel.builder();
        for (int i = 0; i < 12; i++) {
            model.reply(ModelResponse.text("bad"));
        }
        var primary = RecursiveCharacterSplitter.builder().chunkSize(4).chunkOverlap(0).build();
        var fallback = new ModelDocumentSplitter(model.build(), 1, 2);
        var chunks = new CompositeDocumentSplitter(primary, fallback).split("abcdefgh");
        assertEquals(List.of(0, 0, 2, 2, 4, 4, 6, 6),
                chunks.stream().map(c -> c.metadata().get("segmentOffset")).toList());
        assertEquals(List.of(0, 1, 2, 3, 4, 5, 6, 7),
                chunks.stream().map(c -> c.metadata().get("partOffset")).toList());
        assertTrue(chunks.stream().noneMatch(c -> c.metadata().containsKey("generated")));
    }

    @Test
    void modelAndRecursiveResplittingKeepOnlyTheSourceRangeOfAMergedSection() {
        var input = ParsedDocument.builder(SOURCE)
                .addElement(HeadingElement.builder(1, "H").build())
                .addElement(TextElement.builder("abcd").build()).build();
        var header = new HeaderDocumentSplitter(List.of(1));
        var model = new ModelDocumentSplitter(ScriptedChatModel.of(ModelResponse.text(SINGLE)), 10, 10);
        var generated = new CompositeDocumentSplitter(header, model);
        var split = new CompositeDocumentSplitter(generated,
                RecursiveCharacterSplitter.builder().chunkSize(2).chunkOverlap(0).build());
        var output = split.split(input);
        assertTrue(output.size() > 1);
        for (var chunk : output) {
            assertEquals(0, chunk.metadata().get("firstElementIndex"));
            assertEquals(1, chunk.metadata().get("lastElementIndex"));
            assertEquals(true, chunk.metadata().get("generated"));
            assertFalse(chunk.metadata().containsKey("elementIndex"));
            assertFalse(chunk.metadata().containsKey("partOffset"));
            assertFalse(chunk.metadata().containsKey("segmentOffset"));
        }
    }

    @Test
    void atomicBudgetsApplyInsideNestedSplittersWithoutAnyModelCall() {
        var input = ParsedDocument.builder(SOURCE)
                .addElement(HeadingElement.builder(1, "H").build())
                .addElement(CodeBlockElement.builder("abcd").language("java").build())
                .addElement(TableElement.builder().addRow(List.of("abcd")).build())
                .addElement(ImageElement.builder(new byte[]{1}, "image/png").build()).build();
        var header = new HeaderDocumentSplitter(List.of(1), false);
        var script = ScriptedChatModel.of();
        var model = new ModelDocumentSplitter(script, 2, 5);
        var semantic = new SemanticSplitter((texts, cancel) -> {
            throw new AssertionError("Atomic content must not reach the model");
        }, 1, 0.5, 2);
        for (var splitter : List.<DocumentSplitter>of(model, semantic,
                new CompositeDocumentSplitter(header, model),
                new CompositeDocumentSplitter(semantic, header))) {
            var chunks = new CompositeDocumentSplitter(header, splitter).split(input);
            assertEquals(3, chunks.size());
            assertEquals("java", chunks.getFirst().metadata().get("language"));
            assertEquals(ElementType.TABLE, chunks.get(1).elementType());
            assertEquals(ElementType.IMAGE, chunks.getLast().elementType());
            assertFalse(chunks.getLast().metadata().containsKey("oversized"));
            for (var chunk : chunks.subList(0, 2)) {
                assertEquals(true, chunk.metadata().get("oversized"));
                assertEquals(List.of("H"), chunk.metadata().get("headingPath"));
            }
        }
        script.assertExhausted();
    }
}
