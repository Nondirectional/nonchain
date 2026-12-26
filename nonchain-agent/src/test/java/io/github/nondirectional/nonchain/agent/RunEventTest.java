package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RunEventTest {
    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(new RunIdentity("tenant", "alice")).sessionId("home").input("question");
    }

    @Test
    void notificationsAreBoundToAnExplicitRecipientOutsideReplayAndModelInput() {
        var notices = new ArrayList<RunNotice>();
        var input = request().notice("private-ui", "private-body").onNotice(notices::add);
        var snapshot = input.build();
        input.notice("other", "late");
        var model = ScriptedChatModel.of(ModelResponse.text("answer"));
        var spec = AgentSpec.builder().name("helper").model(model).build();
        var live = new ArrayList<RunEvent>();
        var handle = AgentRuntime.builder().build().start(spec, snapshot, live::add);
        var result = handle.await();
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals(List.of(new RunNotice(result.runId(), "private-ui", "private-body")), notices);
        assertFalse(notices.toString().contains("private-"));
        var replay = new ArrayList<RunEvent>();
        handle.subscribe(replay::add);
        assertEquals(live, replay);
        assertFalse(replay.toString().contains("private-"));
        assertEquals(List.of(Message.user("question")), model.calls().getFirst().request().messages());
    }

    @Test
    void untypedNoticesAndFailedDeliveriesNeverBecomeConversationTurns() {
        var notices = new ArrayList<RunNotice>();
        var request = request().notice(null, "one").notice("progress", "two").onNotice(n -> {
            notices.add(n);
            throw new IllegalStateException("observer");
        }).build();
        var model = ScriptedChatModel.of(ModelResponse.text("done"));
        var result = AgentRuntime.builder().build().run(AgentSpec.builder().name("a").model(model).build(), request);
        assertEquals(List.of(new RunNotice(result.runId(), null, "one"),
                new RunNotice(result.runId(), "progress", "two")), notices);
        assertEquals("done", result.output());
        assertEquals(List.of(Message.user("question")), model.calls().getFirst().request().messages());
    }

    @Test
    void missingNoticeRecipientDropsItWithoutChangingTransportOrUsage() {
        var input = request().notice("info", "private-notice").build();
        var model = ScriptedChatModel.of(ModelResponse.text("ok"));
        var result = AgentRuntime.builder().build().run(AgentSpec.builder().name("a").model(model).build(), input);
        assertTrue(result.usage().isEmpty());
        assertFalse(model.calls().getFirst().streaming());
        assertEquals(List.of(Message.user("question")), model.calls().getFirst().request().messages());
        assertThrows(NullPointerException.class, () -> request().notice("info", null));
    }
}
