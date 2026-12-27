package io.github.nondirectional.nonchain.examples.agent;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.Message;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.Set;

import static io.github.nondirectional.nonchain.examples.agent.FileComparison.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class ContextExamplesTest {
    @Test
    void simultaneousHomesKeepIndependentEventsPreferencesAndTraces() {
        var demo = SharedAssistant.run();
        var users = demo.users();
        assertEquals(3, users.size());
        assertEquals(List.of("绿茶", "咖啡", "红茶"), users.stream().map(user -> user.recall().output()).toList());
        assertEquals(3, users.stream().map(user -> user.saved().runId()).distinct().count());
        for (var user : users) {
            assertEquals(RunStatus.COMPLETED, user.saved().status());
            assertEquals(RunStatus.COMPLETED, user.recall().status());
            assertEquals(1, user.home().version());
            assertEquals(1, user.next().version());
            assertEquals("home", user.home().key().sessionId());
            assertEquals("new", user.next().key().sessionId());
            assertEquals(user.home().key().identity(), user.next().key().identity());
            assertEquals(1, user.saved().effects().size());
            assertEquals("APPLIED", user.saved().output());
            assertTrue(user.events().stream().allMatch(e -> e.runId().equals(user.saved().runId())));
            assertEquals(new RunEvent.Terminal(user.saved().runId(), RunStatus.COMPLETED, 2), user.events().getLast());
            assertEquals(List.of(Message.user(SharedAssistant.QUESTION), Message.assistant(user.recall().output())),
                    user.next().transcript().entries());
            assertTrue(user.traceFound());
        }
        assertFalse(demo.foreignTraceFound());
        assertEquals("alice", users.getFirst().home().key().identity().userId());
        assertEquals("alice", users.getLast().home().key().identity().userId());
        assertNotEquals(users.getFirst().home().key().identity().tenantId(), users.getLast().home().key().identity().tenantId());
    }

    @Test
    void competingCommitLeavesOneRememberAndNoEarlySuccess() {
        var demo = SharedAssistant.run();
        assertEquals(RunStatus.FAILED, demo.conflict().status());
        assertEquals(RunFailure.SESSION_CONFLICT, demo.conflict().failure().orElseThrow());
        assertEquals("APPLIED", demo.conflict().output());
        assertEquals(1, demo.writesDuringConflict());
        assertEquals(List.of(RunStatus.FAILED), demo.terminals());
        assertEquals(1, demo.conflict().effects().size());
        assertEquals(ToolEffect.Status.RETURNED, demo.conflict().effects().getFirst().status());
    }

    @Test
    void onlyFittingRequestsAreSentAndTheOriginalTranscriptIsComplete() {
        var demo = FileComparison.run(NORMAL);
        assertEquals(RunStatus.COMPLETED, demo.result().status());
        assertEquals("甲比乙少 10 天。", demo.result().output());
        assertEquals(List.of("甲", "乙"), demo.reads());
        var estimates = demo.result().estimates();
        assertEquals(List.of(2000L, 8100L, 4100L, 8400L, 7168L),
                estimates.stream().map(TokenEstimate::inputTokens).toList());
        assertTrue(estimates.stream().allMatch(e -> e.reservedOutputTokens() == 1024 && e.inputLimitTokens() == 7168));
        assertEquals(List.of(2000L, 4100L, 7168L), demo.sentTokens());
        assertEquals(List.of(7168L, 7168L), demo.summaryChecks());
        assertEquals(2, demo.summaries().size());
        assertTrue(demo.summaries().getLast().contains(FileComparison.FIRST_SUMMARY));
        assertFalse(demo.summaries().getLast().contains(FileComparison.FIRST));
        assertEquals(1, demo.session().version());
        var history = demo.session().transcript().entries();
        assertEquals(6, history.size());
        assertEquals(Message.user(FileComparison.QUESTION), history.getFirst());
        assertEquals(Message.toolResult("甲", FileComparison.FIRST), history.get(2));
        assertEquals(Message.toolResult("乙", FileComparison.SECOND), history.get(4));
        assertEquals(Message.assistant(demo.result().output()), history.getLast());
    }

    @Test
    void aFailedOrOversizedSecondSummaryStopsBeforeTheThirdModelCall() {
        for (var mode : Set.of(FAILED_SUMMARY, OVERSIZED_SUMMARY)) {
            var demo = FileComparison.run(mode);
            assertEquals(RunStatus.BUDGET_EXCEEDED, demo.result().status());
            assertEquals(List.of("甲", "乙"), demo.reads());
            assertEquals(List.of(2000L, 4100L), demo.sentTokens());
            assertEquals(2, demo.summaryChecks().size());
            assertEquals(mode == FAILED_SUMMARY ? 2 : 1, demo.summaries().size());
            assertEquals(0, demo.session().version());
            assertTrue(demo.session().transcript().entries().isEmpty());
        }
    }
}
