package io.github.nondirectional.nonchain.openai;

import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.OutputParseException;
import io.github.nondirectional.nonchain.model.OutputValidationException;
import io.github.nondirectional.nonchain.model.StructuredOutput;
import io.github.nondirectional.nonchain.model.UnsupportedCapabilityException;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class StructuredTransportTest {
    private static final String PERSON = "{\"name\":\"张三\",\"age\":28}";
    private record Person(String name, int age) {}

    private static String withText(String fixture, String text) {
        return fixture.replace("\"4\"", "\"" + text.replace("\"", "\\\"") + "\"");
    }

    @Test
    void typedRequestDeclaresAClosedOrderedSchemaAndPreservesUsageInManualStreams() throws IOException {
        var output = StructuredOutput.of(Person.class);
        try (var server = new LocalEndpoint();
             var model = OpenAICompatibleModel.builder().model("structured").endpoint(server.baseUrl())
                     .capabilities(ModelCapabilities.unknown(STRUCTURED_OUTPUT, STREAMING)).build()) {
            server.json(withText(ProviderRequestTest.ANSWER, PERSON));
            server.stream(withText(ProviderRequestTest.CHUNK, PERSON),
                    """
                    {"choices":[],"usage":{"prompt_tokens":10,"completion_tokens":4,"total_tokens":14}}
                    """);
            assertEquals(new Person("张三", 28), model.generate("张三今年 28 岁", Person.class));
            assertEquals(1, server.requests().size());
            var input = ModelRequest.user("same").toBuilder().outputSchema(output.schema()).build();
            var response = model.stream(input, ignored -> {});
            assertEquals(new Person("张三", 28), output.parse(response));
            assertEquals(14, response.usage().orElseThrow().totalTokens());
            assertEquals(2, server.requests().size());
            for (var request : server.requests()) {
                var format = request.body().required("response_format");
                assertEquals("json_schema", format.required("type").textValue());
                assertTrue(format.at("/json_schema/strict").booleanValue());
                var schema = format.at("/json_schema/schema");
                assertEquals("object", schema.required("type").textValue());
                assertTrue(schema.required("additionalProperties").isBoolean());
                assertFalse(schema.required("additionalProperties").booleanValue());
                assertEquals("[\"name\",\"age\"]", schema.required("required").toString());
                assertEquals("string", schema.at("/properties/name/type").textValue());
                assertEquals("integer", schema.at("/properties/age/type").textValue());
            }
        }
    }

    @Test
    void validationAndParseFailuresAreNotReportedAsTransportErrors() throws IOException {
        try (var server = new LocalEndpoint();
             var model = OpenAICompatibleModel.builder().model("structured").endpoint(server.baseUrl())
                     .capabilities(ModelCapabilities.unknown(STRUCTURED_OUTPUT)).build()) {
            server.json(withText(ProviderRequestTest.ANSWER, PERSON.substring(0, PERSON.length() - 1)));
            server.json(withText(ProviderRequestTest.ANSWER, PERSON.replace("28", "\"二十八\"")));
            assertThrows(OutputParseException.class, () -> model.generate("q", Person.class));
            assertEquals("$.age", assertThrows(OutputValidationException.class,
                    () -> model.generate("q", Person.class)).path());
            assertEquals(2, server.requests().size());
        }
    }

    @Test
    void rejectsUnsupportedOrCancelledRequestsWithoutHttp() throws IOException {
        try (var server = new LocalEndpoint();
             var limited = OpenAICompatibleModel.builder().model("plain").endpoint(server.baseUrl()).build();
             var model = OpenAICompatibleModel.builder().model("structured").endpoint(server.baseUrl())
                     .capabilities(ModelCapabilities.unknown(STRUCTURED_OUTPUT)).build()) {
            record Unsupported(List<?> unknown) {}
            assertThrows(UnsupportedCapabilityException.class, () -> limited.generate("q", Person.class));
            assertThrows(IllegalArgumentException.class, () -> model.generate("q", Unsupported.class));
            var cancelled = ModelRequest.user("q").toBuilder().cancellation(() -> true).build();
            assertThrows(CancellationException.class, () -> model.generate(cancelled, Person.class));
            assertTrue(server.requests().isEmpty());
        }
    }
}
