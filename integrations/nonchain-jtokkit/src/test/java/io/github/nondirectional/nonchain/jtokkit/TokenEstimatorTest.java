package io.github.nondirectional.nonchain.jtokkit;

import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.net.URI;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.Consumer;

import static org.junit.jupiter.api.Assertions.*;

class TokenEstimatorTest {
    private static final JtokkitTokenEstimator ESTIMATOR = JtokkitTokenEstimator.defaults();
    private static final String LONG = "繁體资料 token 123 ".repeat(50);

    private record Model(ModelConfig config) implements ChatModel {
        Model(String name) {
            this(new ModelConfig(name, ModelCapabilities.unknown()));
        }

        @Override public ModelResponse generate(ModelRequest request) {
            throw new AssertionError("An estimate must not generate");
        }

        @Override public ModelResponse stream(ModelRequest request, Consumer<ModelDelta> listener) {
            throw new AssertionError("An estimate must not stream");
        }
    }

    @Test
    void ordinaryTextIncludesLiteralControlSpellingsAndEmptyTextIsFree() {
        assertEquals(0, ESTIMATOR.countText(null));
        assertEquals(0, ESTIMATOR.countText(""));
        assertEquals(4, ESTIMATOR.countText("Hello, world!"));
        assertTrue(ESTIMATOR.countText("<|endoftext|>") > 1);
        assertTrue(ESTIMATOR.countText("<|fim_prefix|>") > 1);
        assertTrue(ESTIMATOR.countText(" ") > 0);
    }

    @Test
    void choosesAnExplicitEncodingOrModelAndDoesNotGuessUnknownNames() {
        var cl = JtokkitTokenEstimator.ofEncoding("cl100k_base");
        var o = JtokkitTokenEstimator.ofEncoding("o200k_base");
        assertEquals(cl.countText(LONG), ESTIMATOR.countText(LONG));
        assertEquals(cl.countText(LONG), JtokkitTokenEstimator.ofModel("gpt-4").countText(LONG));
        assertEquals(o.countText(LONG), JtokkitTokenEstimator.ofModel("gpt-4o").countText(LONG));
        assertNotEquals(cl.countText(LONG), o.countText(LONG));
        var dynamic = JtokkitTokenEstimator.forActiveModel();
        var request = ModelRequest.user(LONG);
        var first = new Model("gpt-4");
        var second = new Model("gpt-4o");
        assertEquals(cl.estimate(first, first.config(), request, false), dynamic.estimate(first, first.config(), request, false));
        assertEquals(o.estimate(second, second.config(), request, true),
                dynamic.estimate(first, second.config(), request, true));
        assertThrows(IllegalArgumentException.class, () -> JtokkitTokenEstimator.ofEncoding("unknown"));
        assertThrows(IllegalArgumentException.class, () -> JtokkitTokenEstimator.ofModel("gpt-4-unknown"));
        assertThrows(IllegalArgumentException.class, () -> dynamic.estimate(first,
                new Model("private").config(), request, false));
    }

    @Test
    void countsEachPartRoleAndMessageWithRequestAndStreamFraming() {
        var question = Message.user("你好，请问今天天气怎么样？");
        var answer = Message.assistant("今天晴");
        var messages = List.of(question, answer);
        assertEquals(0, ESTIMATOR.countMessages(null));
        assertEquals(0, ESTIMATOR.countMessages(List.of()));
        assertEquals(0, ESTIMATOR.countMessage(null));
        long cost = ESTIMATOR.countMessage(question);
        assertEquals(4L + ESTIMATOR.countText("user") + 4 + ESTIMATOR.countText("text")
                + ESTIMATOR.countText(question.text()), cost);
        assertEquals(cost + ESTIMATOR.countMessage(answer), ESTIMATOR.countMessages(messages));
        assertTrue(ESTIMATOR.countMessages(messages) > cost);
        assertTrue(ESTIMATOR.countMessage(Message.user(new TextPart("a"), new TextPart("b")))
                > ESTIMATOR.countMessage(Message.user("ab")));
        var request = ModelRequest.builder().messages(messages).build();
        var model = new Model("local");
        long plain = ESTIMATOR.estimate(model, model.config(), request, false);
        assertEquals(ESTIMATOR.countMessages(messages) + 12, plain);
        assertEquals(plain + 4, ESTIMATOR.estimate(model, model.config(), request, true));
    }

    @Test
    void everyCallFieldAndEachResultIdAffectTheEstimateIndependently() {
        var base = new ToolCall("id", "read", "{}");
        long small = ESTIMATOR.countMessage(Message.assistant("hi", List.of(base)));
        assertTrue(small > ESTIMATOR.countMessage(Message.assistant("hi")));
        for (var call : List.of(new ToolCall(LONG, "read", "{}"), new ToolCall("id", LONG, "{}"),
                new ToolCall("id", "read", LONG))) {
            assertTrue(ESTIMATOR.countMessage(Message.assistant("hi", List.of(call))) > small + 100);
        }
        long shortReply = ESTIMATOR.countMessage(Message.toolResult("id", "response"));
        assertTrue(ESTIMATOR.countMessage(Message.toolResult(LONG, "response")) > shortReply + 100);
        assertTrue(ESTIMATOR.countMessage(Message.toolResult("id", LONG)) > shortReply + 100);
    }

    @Test
    void encodesNestedFieldsEscapingNumbersAndOrderedDefinitionsForToolsAndOutput() {
        var values = new ArrayList<>(Arrays.asList("quoted\"\n", new BigDecimal("1.50"), true, null));
        var fields = new LinkedHashMap<String, Object>();
        fields.put("enum", values);
        fields.put("properties", Map.of("key", Map.of("description", LONG)));
        var document = new JsonSchema(fields);
        var tool = new ToolSchema("tool", "desc", document);
        fields.clear();
        values.clear();
        assertEquals("{\"enum\":[\"quoted\\\"\\n\",1.50,true,null],\"properties\":{\"key\":{\"description\":\""
                + LONG + "\"}}}", SchemaJson.document(document));
        assertEquals("{\"name\":\"tool\",\"description\":\"desc\",\"parameters\":" + SchemaJson.document(document)
                + "}", SchemaJson.function(tool));
        var model = new Model("local");
        var input = ModelRequest.user("hello");
        long base = ESTIMATOR.estimate(model, model.config(), input, false);
        var withTool = input.toBuilder().tools(List.of(tool)).build();
        long measured = ESTIMATOR.estimate(model, model.config(), withTool, false);
        assertEquals(base + 8 + ESTIMATOR.countText("function") + ESTIMATOR.countText(SchemaJson.function(tool)),
                measured);
        assertTrue(measured > base + 100);
        assertTrue(ESTIMATOR.estimate(model, model.config(), withTool.toBuilder().outputSchema(document).build(), false)
                > measured + 100);
    }

    @Test
    void imagesCannotBeMeasuredByCountingTheirUrlsOrIgnoringTheirBytes() {
        var model = new Model("local");
        for (var image : List.of(ImagePart.of("image/png", new byte[]{1}),
                new ImageUrlPart(URI.create("https://example.invalid/private")))) {
            var message = Message.user(new TextPart("question"), image);
            var request = ModelRequest.builder().messages(List.of(message)).build();
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> ESTIMATOR.estimate(model, model.config(), request, false));
            assertFalse(failure.toString().contains("private"));
        }
    }

    @Test
    void sharedEstimatorCanCountTwoEncodingsConcurrently() throws Exception {
        var dynamic = JtokkitTokenEstimator.forActiveModel();
        var models = List.of(new Model("gpt-4"), new Model("gpt-4o"));
        var request = ModelRequest.user(LONG);
        var results = new ArrayList<Future<Long>>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 100; i++) {
                var model = models.get(i % 2);
                results.add(pool.submit(() -> dynamic.estimate(model, model.config(), request, false)));
            }
        }
        var expected = models.stream().map(m -> dynamic.estimate(m, m.config(), request, false)).toList();
        assertNotEquals(expected.getFirst(), expected.getLast());
        for (int i = 0; i < results.size(); i++) {
            assertEquals(expected.get(i % 2), results.get(i).get());
        }
    }

    @Test
    void overflowAndImpossibleCountsCannotMakeNonemptyTextFree() {
        int bound = Integer.MAX_VALUE / 3;
        int largest = bound * 3;
        assertEquals(largest, JtokkitTokenEstimator.checkedCount(bound, () -> largest));
        for (int units : List.of(bound + 1, Integer.MAX_VALUE)) {
            assertThrows(ArithmeticException.class, () -> JtokkitTokenEstimator.checkedCount(units,
                    () -> { throw new AssertionError("must reject before counting"); }));
        }
        for (int invalid : List.of(Integer.MIN_VALUE, -1, 0, Integer.MAX_VALUE)) {
            assertThrows(ArithmeticException.class, () -> JtokkitTokenEstimator.checkedCount(bound, () -> invalid));
        }
        assertThrows(ArithmeticException.class, () -> JtokkitTokenEstimator.checkedCount(1, () -> 4));
        var legacy = JtokkitTokenEstimator.ofEncoding("r50k_base");
        assertEquals(6, legacy.countText("\u4f80\ue040"));
        assertTrue(6L * (bound / 2 + 1) > Integer.MAX_VALUE);
    }
}
