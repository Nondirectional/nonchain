package io.github.nondirectional.nonchain.model;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.STREAMING;
import static org.junit.jupiter.api.Assertions.*;

class RequestIsolationTest {
    @Test
    void concurrentCallsSeeTheirOwnOptionsAndLeaveDefaultsIntact() throws Exception {
        var bothInside = new CountDownLatch(2);
        var config = new ModelConfig("local", ModelCapabilities.of(8192, 4096, STREAMING), 0.3, 256, 0.8);
        ChatModel model = new AbstractChatModel(config) {
            @Override
            protected ModelResponse doGenerate(ModelRequest request) {
                bothInside.countDown();
                try {
                    assertTrue(bothInside.await(5, TimeUnit.SECONDS), "calls failed to overlap");
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    throw new AssertionError(e);
                }
                return ModelResponse.text(request.messages().getFirst().text() + "/"
                        + request.temperature() + "/" + request.maxOutputTokens() + "/" + request.topP());
            }

            @Override
            protected ModelResponse doStream(ModelRequest request, Consumer<ModelDelta> listener) {
                var response = doGenerate(request);
                listener.accept(new ModelDelta.Text(response.text()));
                return response;
            }
        };

        var sync = ModelRequest.user("a").toBuilder().temperature(0.0).maxOutputTokens(12).build();
        var stream = ModelRequest.user("b").toBuilder().temperature(0.9).maxOutputTokens(4096).topP(0.5).build();
        var received = new ArrayList<ModelDelta>();
        try (var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = pool.submit(() -> model.generate(sync));
            var second = pool.submit(() -> model.stream(stream, received::add));
            assertEquals("a/0.0/12/0.8", first.get(10, TimeUnit.SECONDS).text());
            assertEquals("b/0.9/4096/0.5", second.get(10, TimeUnit.SECONDS).text());
        }
        assertEquals(List.of(new ModelDelta.Text("b/0.9/4096/0.5")), received);
        assertEquals("c/0.3/256/0.8", model.chat("c"));
        assertNull(sync.topP());
        assertSame(config, model.config());
        assertEquals(0.3, config.temperature());
        assertEquals(256, config.maxOutputTokens());
    }
}
