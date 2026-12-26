package io.github.nondirectional.nonchain.model;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class StructuredGenerationTest {
    private record Person(String name, int age) {}
    private static final String VALID = "{\"name\":\"张三\",\"age\":28}";

    private static final class Probe extends AbstractChatModel {
        private ModelRequest last;
        private int calls;
        private Runnable onGenerate = () -> {};
        private ModelResponse answer = ModelResponse.text(VALID);

        Probe(ModelCapabilities.Feature... features) {
            super(new ModelConfig("local", ModelCapabilities.of(4096, 256, features), 0.7, 128, 0.9));
        }

        @Override
        protected ModelResponse doGenerate(ModelRequest request) {
            calls++;
            last = request;
            onGenerate.run();
            return answer;
        }
    }

    @Test
    void bindsOnceWithPerRequestOverridesAndLeavesOriginalUntouched() {
        var model = new Probe(STRUCTURED_OUTPUT, PRIVATE_CONTEXT);
        var request = ModelRequest.user("张三今年 28 岁").toBuilder().temperature(0.0)
                .maxOutputTokens(48).privateContext(true).build();
        assertEquals(new Person("张三", 28), model.generate(request, Person.class));
        assertEquals(1, model.calls);
        assertEquals(request.messages(), model.last.messages());
        assertSame(request.cancellation(), model.last.cancellation());
        assertEquals(0.0, model.last.temperature());
        assertEquals(48, model.last.maxOutputTokens());
        assertEquals(0.9, model.last.topP());
        assertTrue(model.last.privateContext());
        assertNull(request.outputSchema());
        assertEquals(StructuredOutput.of(Person.class).schema(), model.last.outputSchema());
        assertEquals(new Person("张三", 28), model.generate(model.last, Person.class));
        assertEquals(2, model.calls);
    }

    @Test
    void unsupportedTypesCapabilitiesCancelledRequestsAndConflictingSchemasNeverDispatch() {
        var unavailable = new Probe();
        assertEquals(STRUCTURED_OUTPUT, assertThrows(UnsupportedCapabilityException.class,
                () -> unavailable.generate("q", Person.class)).feature());
        assertEquals(0, unavailable.calls);
        var model = new Probe(STRUCTURED_OUTPUT);
        record Unsupported(List<Object> items) {}
        assertThrows(IllegalArgumentException.class, () -> model.generate("q", Unsupported.class));
        var request = ModelRequest.user("q").toBuilder().outputSchema(new JsonSchema(Map.of("type", "string"))).build();
        assertThrows(IllegalArgumentException.class, () -> model.generate(request, Person.class));
        var cancelled = request.toBuilder().cancellation(() -> true).build();
        assertThrows(CancellationException.class, () -> model.generate(cancelled, Person.class));
        assertEquals(0, model.calls);
    }

    @Test
    void interruptedOrPartialResultsAreNeverParsedEvenWhenTheirJsonLooksComplete() {
        var model = new Probe(STRUCTURED_OUTPUT);
        var output = StructuredOutput.of(Person.class);
        for (var reason : List.of(StopReason.LENGTH, StopReason.CONTENT_FILTER, StopReason.OTHER)) {
            model.answer = new ModelResponse(VALID, "", List.of(), reason, Optional.empty());
            assertThrows(IllegalStateException.class, () -> model.generate("q", Person.class));
            assertThrows(IllegalStateException.class, () -> output.parse(model.answer));
        }
        model.answer = ModelResponse.tools(List.of(new ToolCall("id", "action", "{}")));
        assertThrows(IllegalStateException.class, () -> model.generate("q", Person.class));
        var cancelled = new AtomicBoolean();
        model.onGenerate = () -> cancelled.set(true);
        model.answer = ModelResponse.text(VALID);
        var request = ModelRequest.user("q").toBuilder().cancellation(cancelled::get).build();
        assertThrows(CancellationException.class, () -> model.generate(request, Person.class));
        assertEquals(5, model.calls);
    }

    @Test
    void syntaxAndValidationFailuresNeverTriggerRetry() {
        var model = new Probe(STRUCTURED_OUTPUT);
        model.answer = ModelResponse.text(VALID.substring(0, VALID.length() - 1));
        assertThrows(OutputParseException.class, () -> model.generate("q", Person.class));
        model.answer = ModelResponse.text(VALID.replace("28", "\"二十八\""));
        assertEquals("$.age", assertThrows(OutputValidationException.class,
                () -> model.generate("q", Person.class)).path());
        assertEquals(2, model.calls);
    }
}
