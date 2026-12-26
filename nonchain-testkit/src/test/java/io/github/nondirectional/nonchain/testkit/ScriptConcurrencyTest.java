package io.github.nondirectional.nonchain.testkit;

import io.github.nondirectional.nonchain.model.ModelDelta;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class ScriptConcurrencyTest {
    @Test
    void callsReserveDifferentStepsWithoutHoldingALockDuringHandlersOrListeners() throws Exception {
        var entered = new CountDownLatch(1);
        var secondStreaming = new CountDownLatch(1);
        var thirdFinished = new CountDownLatch(1);
        var model = ScriptedChatModel.builder()
                .respond(call -> {
                    entered.countDown();
                    await(secondStreaming);
                    return ModelResponse.text("first");
                })
                .reply(ModelResponse.text("second"))
                .reply(ModelResponse.text("third"))
                .build();

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var first = executor.submit(() -> model.chat("A"));
            await(entered);
            var second = executor.submit(() -> model.stream(ModelRequest.user("B"), delta -> {
                if (delta instanceof ModelDelta.Text) {
                    secondStreaming.countDown();
                    await(thirdFinished);
                }
            }));
            await(secondStreaming);
            assertEquals("third", model.chat("C"));
            thirdFinished.countDown();
            assertEquals("second", second.get(5, TimeUnit.SECONDS).text());
            assertEquals("first", first.get(5, TimeUnit.SECONDS));
        }
        model.assertExhausted();
        assertEquals(List.of(1, 2, 3), model.calls().stream().map(ScriptedChatModel.Call::number).toList());
        assertEquals(List.of("A", "B", "C"),
                model.calls().stream().map(c -> c.request().messages().getFirst().text()).toList());
    }

    private static void await(CountDownLatch latch) {
        try {
            assertTrue(latch.await(5, TimeUnit.SECONDS), "Concurrent step did not enter");
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            throw new AssertionError(e);
        }
    }
}
