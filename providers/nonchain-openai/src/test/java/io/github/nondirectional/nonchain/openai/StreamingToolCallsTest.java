package io.github.nondirectional.nonchain.openai;

import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class StreamingToolCallsTest {
    private static final String START = """
            {"choices":[{"index":0,"delta":{"tool_calls":[{"index":1,"id":"b","type":"function","function":{"name":"next","arguments":"{"}},{"index":0,"id":"a","type":"function","function":{"name":"open_current_draft","arguments":"{"}}]}}]}
            """;
    private static final String END = """
            {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"function":{"name":"","arguments":"}"}},{"index":1,"function":{"arguments":"\\"x\\":1}"}}]},"finish_reason":"tool_calls"}]}
            """;

    private static OpenAICompatibleModel model(LocalEndpoint server) {
        return model(server, OpenAIDialect.OPENAI);
    }

    private static OpenAICompatibleModel model(LocalEndpoint server, OpenAIDialect dialect) {
        return OpenAICompatibleModel.builder().model("m").endpoint(server.baseUrl()).dialect(dialect)
                .capabilities(ModelCapabilities.of(4096, 512, TOOLS, STREAMING)).build();
    }

    @Test
    void streamsInterleavedCallsInWireOrderAndJoinsByIndexWithoutReplacingNamesWithBlanks() throws IOException {
        for (var dialect : OpenAIDialect.values()) {
            assertInterleavedCalls(dialect);
        }
    }

    private static void assertInterleavedCalls(OpenAIDialect dialect) throws IOException {
        try (var server = new LocalEndpoint(); var model = model(server, dialect)) {
            server.json("""
                    {"choices":[{"index":0,"message":{"role":"assistant","tool_calls":[
                      {"id":"a","type":"function","function":{"name":"open_current_draft","arguments":"{}"}},
                      {"id":"b","type":"function","function":{"name":"next","arguments":"{\\"x\\":1}"}}]},
                      "finish_reason":"tool_calls"}]}
                    """);
            server.stream(START, END);
            var request = ModelRequest.user("go");
            var expected = model.generate(request);
            var deltas = new ArrayList<ModelDelta>();
            var response = model.stream(request, deltas::add);
            assertEquals(expected, response);
            assertTrue(response.usage().isEmpty());
            assertEquals(List.of(new ToolCall("a", "open_current_draft", "{}"),
                    new ToolCall("b", "next", "{\"x\":1}")), response.toolCalls());
            assertEquals(List.of(
                    new ModelDelta.ToolFragment(1, "b", "next", "{"),
                    new ModelDelta.ToolFragment(0, "a", "open_current_draft", "{"),
                    new ModelDelta.ToolFragment(0, null, "", "}"),
                    new ModelDelta.ToolFragment(1, null, null, "\"x\":1}"),
                    new ModelDelta.Finished(StopReason.TOOL_CALLS)), deltas);
        }
    }

    @Test
    void missingArgumentsOrExplicitNonFunctionTypeAreInvalidInBothModes() throws IOException {
        var calls = List.of(
                """
                {"index":0,"id":"a","type":"function","function":{"name":"f"}}
                """,
                """
                {"index":0,"id":"a","type":"custom","function":{"name":"f","arguments":"{}"}}
                """);
        try (var server = new LocalEndpoint(); var model = model(server)) {
            for (var call : calls) {
                server.json("""
                        {"choices":[{"index":0,"message":{"role":"assistant","tool_calls":[%s]},
                         "finish_reason":"tool_calls"}]}
                        """.formatted(call.replace("\"index\":0,", "")));
                server.stream("""
                        {"choices":[{"index":0,"delta":{"tool_calls":[%s]},"finish_reason":"tool_calls"}]}
                        """.formatted(call.strip()));
                var request = ModelRequest.user("go");
                var deltas = new ArrayList<ModelDelta>();
                assertEquals(ProviderException.Kind.PROTOCOL,
                        assertThrows(ProviderException.class, () -> model.generate(request)).kind());
                assertEquals(ProviderException.Kind.PROTOCOL,
                        assertThrows(ProviderException.class, () -> model.stream(request, deltas::add)).kind());
                assertTrue(deltas.stream().noneMatch(ModelDelta.Finished.class::isInstance));
            }
            server.stream("""
                    {"choices":[{"index":0,"delta":{"tool_calls":[{"index":0,"id":"a","type":"function","function":{"name":"f","arguments":""}}]},"finish_reason":"tool_calls"}]}
                    """);
            assertEquals("", model.stream(ModelRequest.user("go"), ignored -> {}).toolCalls().getFirst().arguments());
        }
    }

    @Test
    void prematureEndInconsistentFieldsOrUnknownIndicesCannotProduceSuccess() throws IOException {
        try (var server = new LocalEndpoint(); var model = model(server)) {
            server.stream(START);
            server.stream(START, END.replace("\"name\":\"\"", "\"name\":\"changed\""));
            server.stream(START, END.replace("\"index\":1", "\"index\":3"));
            server.stream(ProviderRequestTest.CHUNK, ProviderRequestTest.CHUNK);
            for (int i = 0; i < 4; i++) {
                var deltas = new ArrayList<ModelDelta>();
                var failure = assertThrows(ProviderException.class,
                        () -> model.stream(ModelRequest.user("request"), deltas::add));
                assertEquals(ProviderException.Kind.PROTOCOL, failure.kind());
                assertTrue(deltas.stream().noneMatch(ModelDelta.Finished.class::isInstance));
            }
        }
    }

    @Test
    void cancellationAfterFirstDeltaAndListenerExceptionsDoNotGetReclassified() throws IOException {
        try (var server = new LocalEndpoint(); var model = model(server)) {
            server.stream(START, END);
            server.stream(START, END);
            var cancelled = new AtomicBoolean();
            var request = ModelRequest.user("ask").toBuilder().cancellation(cancelled::get).build();
            var events = new ArrayList<ModelDelta>();
            assertThrows(CancellationException.class, () -> model.stream(request, delta -> {
                events.add(delta);
                cancelled.set(true);
            }));
            assertEquals(1, events.size());
            var listenerError = new IllegalStateException("synthetic");
            assertSame(listenerError, assertThrows(IllegalStateException.class,
                    () -> model.stream(ModelRequest.user("ask"), delta -> { throw listenerError; })));
        }
    }
}
