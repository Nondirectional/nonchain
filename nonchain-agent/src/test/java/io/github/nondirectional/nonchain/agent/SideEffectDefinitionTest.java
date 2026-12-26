package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.core.RunId;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.OptionalLong;

import static org.junit.jupiter.api.Assertions.*;

class SideEffectDefinitionTest {
    record Mail(String recipient) {}

    @Test
    void declaringEffectsIsImmutableAndIndependentOfTargetRestrictionAndSchema() {
        class Service {
            @ToolDef(name = "send", description = "mail", sideEffects = true,
                    targetField = "recipient", targets = {"alice", "bob"})
            public String send(ToolContext host, Mail input) {
                return "sent";
            }
        }
        var original = Tool.define("send", "mail", Mail.class, String.class, (c, i) -> "sent");
        var restricted = original.targets("recipient", "alice", "bob");
        var annotated = ToolCatalog.scan(new Service()).find("send");
        assertFalse(original.hasSideEffects());
        assertFalse(restricted.hasSideEffects());
        for (var tool : List.of(annotated, original.withSideEffects().targets("recipient", "alice", "bob"),
                restricted.withSideEffects())) {
            assertTrue(tool.hasSideEffects());
            assertEquals(restricted.schema(), tool.schema());
            assertEquals(List.of("alice", "bob"), tool.targets().names());
            assertSame(tool, tool.withSideEffects());
            assertFalse(tool.schema().parameters().definition().toString().contains("idempotency"));
        }
    }

    @Test
    void operationKeySurvivesStatusChangesButCannotBeReconstructedFromPublicCoordinates() {
        var runId = RunId.create();
        var pending = new ToolEffect(runId, 1, 2, "private-name", ToolEffect.Status.PENDING);
        var otherRun = new ToolEffect(RunId.create(), 1, 2, "private-name", ToolEffect.Status.PENDING);
        var otherStep = new ToolEffect(runId, 2, 2, "private-name", ToolEffect.Status.PENDING);
        var otherSlot = new ToolEffect(runId, 1, 1, "private-name", ToolEffect.Status.PENDING);
        for (var status : ToolEffect.Status.values()) {
            assertEquals(pending.idempotencyKey(), pending.withStatus(status).idempotencyKey());
        }
        var sameCoordinates = new ToolEffect(runId, 1, 2, "private-name", ToolEffect.Status.PENDING);
        for (var other : List.of(otherRun, otherStep, otherSlot, sameCoordinates)) {
            assertNotEquals(pending.idempotencyKey(), other.idempotencyKey());
        }
        assertThrows(IllegalArgumentException.class, () ->
                new ToolEffect(runId, 0, 1, "send", ToolEffect.Status.RETURNED));
        assertThrows(IllegalArgumentException.class, () ->
                new ToolEffect(runId, 1, -1, "send", ToolEffect.Status.RETURNED));
        assertThrows(IllegalArgumentException.class, () ->
                new ToolEffect(runId, 1, 1, "", ToolEffect.Status.RETURNED));
        assertThrows(IllegalArgumentException.class, () ->
                new ToolEffect(runId, 1, 1, "send", ToolEffect.Status.RETURNED, ""));
        assertFalse(pending.toString().contains("private-"));
        assertFalse(pending.toString().contains(pending.idempotencyKey()));
    }

    @Test
    void snapshotsAreOrderedImmutableAndBelongToTheCurrentRun() {
        var runId = RunId.create();
        var first = new ToolEffect(runId, 1, 1, "private-send", ToolEffect.Status.RETURNED);
        var second = new ToolEffect(runId, 1, 2, "private-send", ToolEffect.Status.UNKNOWN);
        var effects = new ArrayList<>(List.of(first, second));
        var result = snapshot(runId, effects);
        effects.clear();
        assertEquals(List.of(first, second), result.effects());
        assertThrows(UnsupportedOperationException.class, () -> result.effects().clear());
        assertFalse(result.toString().contains("private-"));
        assertThrows(IllegalArgumentException.class, () -> snapshot(RunId.create(), List.of(first)));
        assertThrows(IllegalArgumentException.class, () -> snapshot(runId, List.of(first, first)));
        assertThrows(IllegalArgumentException.class, () -> snapshot(runId, List.of(second, first)));
        assertThrows(IllegalArgumentException.class, () ->
                snapshot(runId, List.of(first.withStatus(ToolEffect.Status.PENDING))));
    }

    private static RunResult snapshot(RunId runId, List<ToolEffect> effects) {
        return new RunResult(runId, RunStatus.FAILED, "", List.of(), Optional.empty(), OptionalLong.empty(),
                Optional.of(RunFailure.WORKER_ERROR), effects);
    }

    @Test
    void discoveryAndOrdinaryToolsHaveNoOperationKey() {
        var spec = AgentSpec.builder().name("bot").model(ScriptedChatModel.of()).build();
        var input = RunRequest.builder().identity(new RunIdentity("tenant", "alice")).input("one")
                .sessionId("home").build();
        var run = new Run(spec, input, Session.empty(SessionKey.of(spec, input)));
        assertTrue(new ToolContext(run).idempotencyKey().isEmpty());
        var effect = new ToolEffect(run.id, 1, 1, "send", ToolEffect.Status.PENDING);
        var context = new ToolContext(run, effect);
        assertEquals(Optional.of(effect.idempotencyKey()), context.idempotencyKey());
        assertFalse(context.toString().contains(effect.idempotencyKey()));
    }
}
