package io.github.nondirectional.nonchain.testkit;

import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class ScriptedChatModelTest {
    private static final ModelRequest REQUEST = ModelRequest.user("secret");

    @Test
    void replaysCapturedDeltasAndSnapshotsTheScriptAndHistory() {
        var deltas = new ArrayList<ModelDelta>(List.of(
                new ModelDelta.Text("a"), new ModelDelta.Text("b"), new ModelDelta.Finished(StopReason.STOP)));
        var answer = ModelResponse.text("ab").withUsage(new TokenUsage(8, 2));
        var builder = ScriptedChatModel.builder().reply(answer, deltas)
                .respond(call -> ModelResponse.text(call.request().messages().getLast().text()));
        var model = builder.build();
        builder.reply(ModelResponse.text("late"));
        deltas.clear();

        var received = new ArrayList<ModelDelta>();
        assertEquals(answer, model.stream(REQUEST, received::add));
        assertEquals(List.of(new ModelDelta.Text("a"), new ModelDelta.Text("b"),
                new ModelDelta.Finished(StopReason.STOP)), received);
        var first = model.calls();
        assertThrows(AssertionError.class, model::assertExhausted);
        var last = model.generate(REQUEST);
        assertEquals("secret", last.text());
        assertTrue(last.usage().isEmpty());
        assertTrue(first.getFirst().streaming());
        assertFalse(model.calls().getLast().streaming());
        assertEquals(1, first.size());
        assertThrows(UnsupportedOperationException.class, first::clear);
        assertEquals(2, model.callCount());
        model.assertExhausted();
        var failure = assertThrows(AssertionError.class, () -> model.generate(REQUEST));
        assertFalse(failure.getMessage().contains("secret"));
        assertEquals(3, model.callCount());
        assertThrows(AssertionError.class, model::assertExhausted);
    }

    @Test
    void replaysFailuresWithOnlyTheConfiguredStreamingPrefix() {
        var prefix = new ModelDelta[]{new ModelDelta.Text("partial")};
        var model = ScriptedChatModel.builder()
                .fail(() -> new IllegalArgumentException("sync"))
                .fail(() -> new IllegalStateException("interrupted"), prefix).build();
        prefix[0] = new ModelDelta.Text("changed");
        var received = new ArrayList<ModelDelta>();
        assertThrows(IllegalArgumentException.class, () -> model.generate(REQUEST));
        assertThrows(IllegalStateException.class, () -> model.stream(REQUEST, received::add));
        assertEquals(List.of(new ModelDelta.Text("partial")), received);
        model.assertExhausted();
    }

    @Test
    void cancellationAndCapabilityRejectionBeforeDispatchLeaveTheScriptUntouched() {
        var model = ScriptedChatModel.builder().config(new ModelConfig("local", ModelCapabilities.unknown()))
                .reply(ModelResponse.text("ok")).build();
        assertThrows(UnsupportedCapabilityException.class, () -> model.stream(REQUEST, d -> fail()));
        assertThrows(CancellationException.class,
                () -> model.generate(REQUEST.toBuilder().cancellation(() -> true).build()));
        assertEquals(0, model.callCount());
        assertEquals("ok", model.chat("ok"));
        model.assertExhausted();
    }

    @Test
    void cancellingTheLastPrefixDeltaPreventsTheNextScriptedAction() {
        var cancelled = new AtomicBoolean();
        var model = ScriptedChatModel.builder()
                .fail(() -> fail("exception supplier must not run"), new ModelDelta.Text("prefix")).build();
        var request = REQUEST.toBuilder().cancellation(cancelled::get).build();
        assertThrows(CancellationException.class, () -> model.stream(request, ignored -> cancelled.set(true)));
        model.assertExhausted();
    }

    @Test
    void cancellationFromFirstDeltaConsumesOneStepAndStopsDelivery() {
        var model = ScriptedChatModel.of(ModelResponse.text("answer"), ModelResponse.text("next"));
        var cancelled = new AtomicBoolean();
        var received = new ArrayList<ModelDelta>();
        assertThrows(CancellationException.class,
                () -> model.stream(REQUEST.toBuilder().cancellation(cancelled::get).build(), delta -> {
                    received.add(delta);
                    cancelled.set(true);
                }));
        assertEquals(List.of(new ModelDelta.Text("answer")), received);
        assertEquals("next", model.chat("another"));
        model.assertExhausted();
    }
}
