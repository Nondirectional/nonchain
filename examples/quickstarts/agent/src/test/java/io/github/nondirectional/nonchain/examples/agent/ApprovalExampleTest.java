package io.github.nondirectional.nonchain.examples.agent;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Map;

import static io.github.nondirectional.nonchain.examples.agent.DraftApproval.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(25)
class ApprovalExampleTest {
    @Test
    void theParentReceivesSteeringAndOnlyTheApprovedActionExecutesOnce() throws Exception {
        var demo = DraftApproval.run(APPROVE);
        var result = demo.result();
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals("已发信", result.output());
        assertEquals(List.of(RunStatus.WAITING_APPROVAL), demo.waiting());
        assertEquals(1, demo.items().size());
        var item = demo.items().getFirst();
        assertEquals(result.runId(), item.runId());
        assertEquals("sendMail", item.toolName());
        assertEquals(3, item.step());
        assertEquals(1, item.position());
        assertTrue(item.origin().isEmpty());
        assertEquals(Map.of("to", "项目组", "body", DraftApproval.DRAFT), item.arguments());
        assertEquals(item.arguments(), item.rawArguments());
        assertFalse(demo.duplicateAccepted());
        assertEquals(List.of(new DraftApproval.Mail("项目组", DraftApproval.DRAFT)), demo.sent());
        assertEquals(1, result.effects().size());
        assertTrue(demo.parentInputs().get(2).contains(Message.user(DraftApproval.STEERING)));
        assertTrue(demo.parentInputs().get(2).contains(Message.toolResult("read", DraftApproval.DRAFT)));
        assertEquals(Message.toolResult("child", "TOOL_NOT_AVAILABLE"), demo.childReply());
        var child = result.children().getFirst();
        assertTrue(child.link().background());
        assertEquals(RunStatus.COMPLETED, child.status());
        assertEquals(2, child.modelCalls());
    }

    @Test
    void denialRevocationAndCancellationDoNotSend() throws Exception {
        for (var mode : List.of(REJECT, REVOKE_SEND, CANCEL_APPROVAL, CANCEL_WRITER)) {
            var demo = DraftApproval.run(mode);
            assertTrue(demo.sent().isEmpty(), mode.name());
            assertTrue(demo.result().effects().isEmpty());
            assertEquals(mode == CANCEL_WRITER ? 0 : 1, demo.items().size());
            if (mode == CANCEL_APPROVAL || mode == CANCEL_WRITER) {
                assertEquals(RunStatus.CANCELLED, demo.result().status());
                if (mode == CANCEL_WRITER) assertEquals(RunStatus.CANCELLED, demo.result().children().getFirst().status());
            } else {
                assertEquals("未发信", demo.result().output());
                assertInstanceOf(ToolResult.Denied.class, demo.result().steps().get(2).toolResults().getFirst().result());
            }
        }
    }

    @Test
    void changingEitherFieldRequiresFreshApproval() throws Exception {
        for (var mode : List.of(CHANGE_BODY, CHANGE_RECIPIENT)) {
            var demo = DraftApproval.run(mode);
            assertEquals(3, demo.items().size());
            var items = demo.items();
            assertNotEquals(items.get(0).arguments(), items.get(1).arguments());
            assertEquals(items.get(1).arguments(), items.get(2).arguments());
            assertEquals(3, demo.waiting().stream().filter(s -> s == RunStatus.WAITING_APPROVAL).count());
            var steps = demo.result().steps();
            assertInstanceOf(ToolResult.Denied.class, steps.get(2).toolResults().getFirst().result());
            assertInstanceOf(ToolResult.Denied.class, steps.get(3).toolResults().getFirst().result());
            assertInstanceOf(ToolResult.Success.class, steps.get(4).toolResults().getFirst().result());
            assertEquals(List.of(new DraftApproval.Mail(mode == CHANGE_RECIPIENT ? "组长" : "项目组",
                    mode == CHANGE_BODY ? "修订稿" : DraftApproval.DRAFT)), demo.sent());
        }
    }

    @Test
    void revokingTheReadBeforeDeliveryWithholdsTheCompletedDraft() throws Exception {
        var demo = DraftApproval.run(REVOKE_DELIVERY);
        assertEquals(RunStatus.COMPLETED, demo.result().children().getFirst().status());
        assertInstanceOf(ToolResult.Denied.class, demo.result().steps().get(1).toolResults().getFirst().result());
        assertTrue(demo.parentInputs().stream().flatMap(List::stream).noneMatch(m -> m.text().contains(DraftApproval.DRAFT)));
        assertTrue(demo.items().isEmpty());
        assertTrue(demo.sent().isEmpty());
    }

    @Test
    void revokedQueuedWriterNeverRuns() {
        var queued = DraftApproval.revokeInQueue();
        assertEquals(RunStatus.COMPLETED, queued.result().status());
        assertEquals(2, queued.result().children().size());
        assertEquals(RunStatus.CANCELLED, queued.result().children().getLast().status());
        assertEquals(0, queued.result().children().getLast().modelCalls());
        assertEquals(0, queued.writerCalls());
        assertEquals(1, queued.denials());
    }
}
