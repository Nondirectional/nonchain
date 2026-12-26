package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.OutputParseException;
import io.github.nondirectional.nonchain.model.OutputValidationException;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.concurrent.CancellationException;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.TraceFixture.*;
import static org.junit.jupiter.api.Assertions.*;

class ToolSchemaTest {
    private record WeatherInput(String city) {}
    private record WeatherOutput(String city, double temperature) {}
    private record Scalars(String city, int n, long count, double d, boolean flag, Optional<String> text) {}
    private record Numbers(List<Double> points) {}
    private record Tags(String[] tags) {}
    private record Values(int[] items) {}
    private record Words(List<String> items) {}
    private record Data(Map<String, Object> data) {}
    private record Members(Set<String> members) {}

    private static final class Examples {
        private ToolContext observed;
        private int[] receivedArray;
        private List<String> receivedList;
        private Set<String> receivedSet;

        @ToolDef(name = "weather", description = "查询城市天气")
        public WeatherOutput query(WeatherInput input, ToolContext context) {
            observed = context;
            return new WeatherOutput(input.city(), 18);
        }

        @ToolDef(name = "count", description = "Count points")
        public int count(ToolContext context, Numbers input) {
            observed = context;
            return input.points().size();
        }

        @ToolDef(name = "tags", description = "First tag")
        public String first(Tags input) {
            return input.tags()[0];
        }

        @ToolDef(name = "values", description = "Values")
        public String values(Values input) {
            receivedArray = input.items();
            return Arrays.toString(receivedArray);
        }

        @ToolDef(name = "words", description = "Words")
        public String words(Words input) {
            receivedList = input.items();
            return receivedList.toString();
        }

        @ToolDef(name = "data", description = "Match")
        public boolean match(Data input) {
            return input.data().get("nested").equals(List.of("value"));
        }

        @ToolDef(name = "members", description = "Unique")
        public String unique(Members input) {
            receivedSet = input.members();
            return String.join(",", receivedSet);
        }
    }

    private static ToolContext context() {
        return new ToolContext(run(ScriptedChatModel.of(), input().build(), Telemetry.off()));
    }

    private static Map<?, ?> property(Tool<?, ?> tool, String field) {
        var properties = (Map<?, ?>) tool.schema().parameters().definition().get("properties");
        assertEquals(Set.of(field), properties.keySet());
        return (Map<?, ?>) properties.get(field);
    }

    @Test
    void aTypedAndAnAnnotatedToolShareTheSameSchemaAndReceiveOnlyTheExplicitHostContext() throws Exception {
        var seen = new AtomicReference<ToolContext>();
        var weather = Tool.define("weather", "查询城市天气", WeatherInput.class, WeatherOutput.class,
                (context, input) -> {
                    seen.set(context);
                    return new WeatherOutput(input.city(), 18);
                });
        var examples = new Examples();
        var annotated = ToolCatalog.scan(examples).find("weather");
        assertEquals(weather.schema(), annotated.schema());
        assertEquals(Map.of("type", "string"), property(annotated, "city"));
        assertEquals(List.of("city"), annotated.schema().parameters().definition().get("required"));
        var host = context();
        var json = "{\"city\":\"上海\"}";
        var expected = new WeatherOutput("上海", 18);
        assertEquals(expected, weather.invoke(host, json));
        assertEquals(expected, annotated.invoke(host, json));
        assertSame(host, seen.get());
        assertSame(host, examples.observed);
        assertEquals("sensitive-user", host.identity().userId());
        assertEquals("sensitive-session", host.session().sessionId());
        assertNotNull(host.runId());
        assertFalse(host.toString().contains("sensitive-"));
        assertThrows(NullPointerException.class, () -> annotated.invoke(null, json));
        assertThrows(NullPointerException.class, () -> weather.invoke(null, json));
        assertThrows(OutputValidationException.class, () -> annotated.invoke(context(),
                "{\"city\":\"杭州\",\"context\":{\"userId\":\"forged\"}}"));
        assertSame(host, examples.observed);
    }

    @Test
    void strongTypesPreserveScalarsAndExplicitlyOptionalNulls() throws Exception {
        var tool = Tool.define("scalar", "test", Scalars.class, String.class, (context, value) ->
                value.city() + "|" + value.n() + "|" + value.count() + "|" + value.d() + "|"
                        + value.flag() + "|" + value.text().isPresent());
        assertEquals("北京|12|12|1.5|true|false", tool.invoke(context(), """
                {"city":"北京","n":12,"count":12,"d":1.5,"flag":true,"text":null}
                """));
    }

    @Test
    void annotatedListsArraysMapsAndSetsHavePreciseSchemasAndBindJavaValues() throws Exception {
        var examples = new Examples();
        var catalog = ToolCatalog.scan(examples);
        var host = context();
        var numbers = catalog.find("count");
        assertEquals(Map.of("type", "array", "items", Map.of("type", "number")), property(numbers, "points"));
        assertEquals(3, numbers.invoke(host, "{\"points\":[1.5,2,3]}"));
        assertSame(host, examples.observed);
        var tags = catalog.find("tags");
        assertEquals(Map.of("type", "array", "items", Map.of("type", "string")), property(tags, "tags"));
        assertEquals("first", tags.invoke(host, "{\"tags\":[\"first\",\"second\"]}"));
        var data = catalog.find("data");
        assertEquals("object", property(data, "data").get("type"));
        assertFalse(property(data, "data").containsKey("items"));
        assertEquals(true, data.invoke(host, "{\"data\":{\"nested\":[\"value\"]}}"));
        var values = catalog.find("values");
        assertEquals(Map.of("type", "integer"), property(values, "items").get("items"));
        assertEquals("[1, 2]", values.invoke(host, "{\"items\":[1,2]}"));
        assertArrayEquals(new int[]{1, 2}, examples.receivedArray);
        assertEquals("[a, b]", catalog.find("words").invoke(host, "{\"items\":[\"a\",\"b\"]}"));
        assertEquals(List.of("a", "b"), examples.receivedList);
        assertEquals("x,y", catalog.find("members").invoke(host, "{\"members\":[\"x\",\"x\",\"y\"]}"));
        assertEquals(Set.of("x", "y"), examples.receivedSet);
        assertEquals("b,a", catalog.find("members").invoke(host, "{\"members\":[\"b\",\"a\",\"b\"]}"));
    }

    @Test
    void validationAndCancellationPrecedeHandlerInvocation() {
        var calls = new AtomicInteger();
        var tool = Tool.define("lookup", "Validate", WeatherInput.class, String.class, (host, input) -> {
            calls.incrementAndGet();
            return input.city();
        });
        assertThrows(OutputParseException.class, () -> tool.invoke(context(), "{"));
        assertThrows(OutputValidationException.class, () -> tool.invoke(context(), "{\"city\":3}"));
        var cancelled = new ToolContext(run(ScriptedChatModel.of(),
                input().cancellation(() -> true).build(), Telemetry.off()));
        assertThrows(CancellationException.class, () -> tool.invoke(cancelled, "{\"city\":\"北京\"}"));
        assertEquals(0, calls.get());
    }

    @Test
    void catalogAndDefinitionFreezeRegistrationOrderAndRejectNameCollisions() {
        var first = Tool.define("z", "test", WeatherInput.class, String.class, (host, value) -> value.city());
        var second = Tool.define("a", "test", WeatherInput.class, String.class, (host, value) -> value.city());
        Tool<?, ?>[] definitions = {first, second};
        var builder = AgentSpec.builder().name("test").model(ScriptedChatModel.of()).tools(definitions);
        definitions[0] = second;
        var spec = builder.build();
        var scanned = ToolCatalog.scan(new Examples());
        builder.tools(scanned);
        assertEquals(List.of(first.schema(), second.schema()), spec.tools().schemas());
        assertSame(scanned, builder.build().tools());
        assertThrows(UnsupportedOperationException.class, spec.tools().schemas()::clear);
        assertEquals(List.of("count", "data", "members", "tags", "values", "weather", "words"),
                scanned.schemas().stream().map(schema -> schema.name()).toList());
        assertThrows(IllegalArgumentException.class, () -> ToolCatalog.of(first, first));
        assertTrue(spec(ScriptedChatModel.of()).tools().schemas().isEmpty());
    }

    @Test
    void annotationScanningRejectsAmbiguousHandlersAndContextInBusinessInput() {
        class Duplicate {
            @ToolDef(name = "same", description = "a")
            public String first(WeatherInput input) { return input.city(); }

            @ToolDef(name = "same", description = "b")
            public String second(WeatherInput input) { return input.city(); }
        }
        class Private {
            @ToolDef(name = "private", description = "test")
            private String invoke(WeatherInput input) { return input.city(); }
        }
        class TwoRecords {
            @ToolDef(name = "two", description = "test")
            public String invoke(WeatherInput first, WeatherInput other) { return first.city(); }
        }
        class OnlyContext {
            @ToolDef(name = "bad", description = "test")
            public String invoke(ToolContext context) { return "bad"; }
        }
        class NoResult {
            @ToolDef(name = "bad", description = "test")
            public void invoke(WeatherInput input) {}
        }
        class Static {
            @ToolDef(name = "bad", description = "test")
            public static String invoke(WeatherInput input) { return input.city(); }
        }
        for (var invalid : List.of(new Object(), new Duplicate(), new Private(), new TwoRecords(), new OnlyContext(),
                new NoResult(), new Static())) {
            assertThrows(IllegalArgumentException.class, () -> ToolCatalog.scan(invalid));
        }
        record WithContext(ToolContext context) {}
        record WithIdentity(RunIdentity identity) {}
        assertThrows(IllegalArgumentException.class,
                () -> Tool.define("bad", "", WithContext.class, String.class, (host, value) -> "ok"));
        assertThrows(IllegalArgumentException.class,
                () -> Tool.define("bad", "", WithIdentity.class, String.class, (host, value) -> "ok"));
        assertThrows(IllegalArgumentException.class,
                () -> Tool.define("bad", "", WeatherInput.class, Object.class, (host, value) -> "ok"));
    }

    @Test
    void registrationAloneCannotExposeOrExecuteAnAction() {
        var calls = new AtomicInteger();
        var weather = Tool.define("weather", "secret description", WeatherInput.class, String.class, (host, input) -> {
            calls.incrementAndGet();
            return input.city();
        });
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(
                new ToolCall("call", "weather", "{\"city\":\"here\"}"))), DONE);
        var spec = AgentSpec.builder().name("test").model(model).tools(weather).build();
        var result = AgentRuntime.builder().build().run(spec, input().build());
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals(0, calls.get());
        assertTrue(model.calls().stream().allMatch(call -> call.request().tools().isEmpty()));
        assertEquals(List.of(new ToolAction("call", ToolDispatcher.UNAVAILABLE)), result.steps().getFirst().toolResults());
        assertFalse(spec.tools().toString().contains("secret"));
        assertFalse(weather.toString().contains("secret"));
        model.assertExhausted();
    }

    @Test
    void contextAndInputAreLocalToEachInvocationOfASharedTool() throws Exception {
        var tool = Tool.define("read", "Read", WeatherInput.class, String.class,
                (host, input) -> host.identity().userId() + "/" + input.city());
        var calls = new ArrayList<Future<String>>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            for (int i = 0; i < 100; i++) {
                int index = i;
                calls.add(pool.submit(() -> {
                    var request = input().identity(new RunIdentity("org", "u" + index)).build();
                    var host = new ToolContext(run(ScriptedChatModel.of(), request, Telemetry.off()));
                    return tool.invoke(host, "{\"city\":\"c" + index + "\"}");
                }));
            }
            for (int i = 0; i < calls.size(); i++) {
                assertEquals("u" + i + "/c" + i, calls.get(i).get());
            }
        }
    }

    @Test
    void integerListsHaveAnIntegerElementSchemaAndRejectDecimals() throws Exception {
        record Points(List<Integer> points) {}
        class Integers {
            @ToolDef(name = "points", description = "Integer points")
            public String points(Points input) {
                return input.points().toString();
            }
        }
        var annotated = ToolCatalog.scan(new Integers()).find("points");
        var typed = Tool.define("points", "Integer points", Points.class, String.class,
                (host, input) -> input.points().toString());
        assertEquals(annotated.schema(), typed.schema());
        assertEquals(Map.of("type", "array", "items", Map.of("type", "integer")), property(annotated, "points"));
        assertEquals("[3, 1]", annotated.invoke(context(), "{\"points\":[3,1]}"));
        assertThrows(OutputValidationException.class, () -> annotated.invoke(context(), "{\"points\":[3,1.5]}"));
        assertThrows(OutputValidationException.class, () -> typed.invoke(context(), "{\"points\":[3,1.5]}"));
    }
}
