package io.github.nondirectional.nonchain.openai;

import io.github.nondirectional.nonchain.model.Embedding;
import org.junit.jupiter.api.Test;

import java.io.IOException;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class EmbeddingTransportTest {
    private static String response(String rows) {
        return "{\"object\":\"list\",\"model\":\"e\",\"data\":[" + rows + "]}";
    }

    private static String row(int index, String values) {
        return "{\"object\":\"embedding\",\"index\":" + index + ",\"embedding\":[" + values + "]}";
    }

    @Test
    void ordersVectorsBySourceIndexAndRequestsAnExplicitDimension() throws IOException {
        try (var server = new LocalEndpoint();
             var model = new OpenAICompatibleEmbeddingModel(server.baseUrl(), "fixture", "e", 2)) {
            server.json(response(row(1, "3,4") + "," + row(0, "1,2")));
            var vectors = model.embedAll(List.of("a", "b"));
            assertEquals(List.of(Embedding.of(1, 2), Embedding.of(3, 4)), vectors);
            assertThrows(UnsupportedOperationException.class, vectors::clear);
            var wire = server.requests().getFirst();
            assertEquals("/v1/embeddings", wire.path());
            assertEquals("e", wire.body().required("model").textValue());
            assertEquals("a", wire.body().at("/input/0").textValue());
            assertEquals("b", wire.body().at("/input/1").textValue());
            assertEquals(2, wire.body().required("dimensions").intValue());
            assertEquals("float", wire.body().required("encoding_format").textValue());
            server.json(response(row(0, "1")));
            assertThrows(ProviderException.class, () -> model.embed("a"));
        }
    }

    @Test
    void rejectsMissingRepeatedInvalidAndInconsistentRows() throws IOException {
        try (var server = new LocalEndpoint();
             var model = new OpenAICompatibleEmbeddingModel(server.baseUrl(), null, "e", null)) {
            String first = row(0, "1,2");
            for (String rows : List.of(first, first + "," + first, first + "," + row(2, "3,4"),
                    first + "," + row(-1, "3,4"), first + "," + row(1, "3"), row(0, "") + "," + row(1, ""))) {
                server.json(response(rows));
                var failure = assertThrows(ProviderException.class, () -> model.embedAll(List.of("a", "b")));
                assertEquals(ProviderException.Kind.PROTOCOL, failure.kind());
            }
            server.json(response(row(0, "1,2,3")));
            assertEquals(3, model.embed("abc").dimensions());
            assertFalse(server.requests().getLast().body().has("dimensions"));
        }
    }

    @Test
    void rejectsEncodedDataInsteadOfSilentlyTruncatingTrailingBytes() throws IOException {
        try (var server = new LocalEndpoint();
             var model = new OpenAICompatibleEmbeddingModel(server.baseUrl(), null, "e", null)) {
            for (var data : List.of("AACAPwA=", "AACAPw==")) {
                server.json(response("{\"index\":0,\"embedding\":\"" + data + "\"}"));
                assertEquals(ProviderException.Kind.PROTOCOL,
                        assertThrows(ProviderException.class, () -> model.embed("input")).kind());
            }
        }
    }

    @Test
    void doesNotDispatchEmptyOrCancelledInput() throws IOException {
        try (var server = new LocalEndpoint();
             var model = new OpenAICompatibleEmbeddingModel(server.baseUrl(), null, "e", null)) {
            assertThrows(IllegalArgumentException.class, () -> model.embedAll(List.of()));
            assertThrows(IllegalArgumentException.class, () -> model.embedAll(List.of("a", " ")));
            var checks = new AtomicInteger();
            assertThrows(CancellationException.class, () -> model.embedAll(List.of("hi"),
                    () -> checks.incrementAndGet() == 2));
            assertEquals(2, checks.get());
            assertTrue(server.requests().isEmpty());
        }
    }
}
