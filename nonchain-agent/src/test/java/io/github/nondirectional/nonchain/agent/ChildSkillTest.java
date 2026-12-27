package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ChildSkillTest {
    @Test
    void childSkillsUseTheirOwnRolesAndPrivateProgressWhileOrdinaryToolsStillRun() {
        for (int mode = 0; mode < 3; mode++) {
            var actions = new ArrayList<String>();
            var model = ScriptedChatModel.of(foreground(), ModelResponse.text("parent done"));
            var kid = ScriptedChatModel.of(call("s", "checklist"), call("t", "check"), ModelResponse.text("done"));
            var skill = Skill.of("checklist", "review", "private list");
            var tool = Tool.define("check", "check", Empty.class, String.class, (ctx, args) -> {
                actions.add(ctx.session().agentId());
                return "checked";
            });
            var writer = child(kid).tools(tool);
            if (mode != 0) {
                writer.skills(mode == 1 ? skill : skill.asUserMessage());
            }
            var events = new ArrayList<RunEvent>();
            var progress = new ArrayList<ChildProgress>();
            try (var runtime = AgentRuntime.builder().authorization(a -> true).build()) {
                var input = request().onEvent(events::add).onChildProgress(progress::add).build();
                var result = runtime.run(parent(model).delegates(writer.build()).build(), input);
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals("parent done", result.output());
                var link = result.children().getFirst().link();
                assertEquals(RunStatus.COMPLETED, result.children().getFirst().status());
                assertEquals(List.of("writer"), actions);
                assertTrue(events.stream().allMatch(event -> event.runId().equals(result.runId())));
                assertTrue(progress.stream().allMatch(event -> event.link().equals(link)));
                var inner = progress.stream().flatMap(e -> e.event().stream()).toList();
                assertEquals(mode == 0 ? 0 : 1, inner.stream().filter(RunEvent.SkillActivated.class::isInstance).count());
                assertEquals(3, inner.stream().filter(RunEvent.StepStarted.class::isInstance).count());
                assertEquals(1, inner.stream().filter(RunEvent.ToolStarted.class::isInstance).count());
                assertEquals(1, inner.stream().filter(RunEvent.ToolFinished.class::isInstance).count());
                assertEquals(new RunEvent.Terminal(link.runId(), RunStatus.COMPLETED, 3), inner.getLast());
                assertFalse((progress.toString() + events).contains("private list"));
                assertFalse((progress.toString() + events).contains("checklist"));
                assertFalse(model.calls().getLast().request().messages().stream()
                        .anyMatch(m -> m.text().contains("private list")));
            }
            var followUp = kid.calls().get(1).request().messages();
            if (mode == 0) {
                assertEquals(Message.toolResult("s", "TOOL_NOT_AVAILABLE"), followUp.getLast());
            } else {
                assertEquals(mode == 1 ? Message.system("private list")
                        : Message.user("[Skill: checklist]\nprivate list"), followUp.getLast());
                assertEquals("s", followUp.get(followUp.size() - 2).toolCallId());
            }
            assertEquals(Message.toolResult("t", "checked"), kid.calls().getLast().request().messages().getLast());
            kid.assertExhausted();
        }
    }

    @Test
    void sharingAnActiveUserSkillRequiresOptInAndBothPolicies() {
        for (int mode = 0; mode < 4; mode++) {
            var skill = Skill.of("guide", "help", "parent guide").asUserMessage();
            var model = ScriptedChatModel.of(call("s", "guide"), foreground(), ModelResponse.text("final"));
            var kid = ScriptedChatModel.of(ModelResponse.text("reply"));
            var target = Delegation.to(child(kid).build());
            if (mode != 0) {
                target.inheritUserSkills("guide");
            }
            if (mode == 1) {
                target.authorization(a -> !a.toolName().equals("guide"));
            }
            var mismatched = new ArrayList<TraceContext>();
            var revoked = new AtomicBoolean();
            boolean withdraw = mode == 2;
            var spec = parent(model).instructions("system-only").skills(skill).delegations(target.build()).build();
            try (var app = AgentRuntime.builder().telemetry(Telemetry.metadata(new InMemoryTraceStore(4)))
                    .authorization(a -> {
                        TraceContext.current().filter(t -> !t.runId().equals(a.context().runId()))
                                .ifPresent(mismatched::add);
                        return !a.toolName().equals("guide") || !revoked.get();
                    })
                    .beforeToolCall(a -> {
                        revoked.set(withdraw);
                        return true;
                    }).build()) {
                assertEquals(RunStatus.COMPLETED, app.run(spec, request().build()).status());
            }
            assertEquals(List.of(), mismatched);
            var messages = kid.calls().getFirst().request().messages();
            var rule = Message.user("[Skill: guide]\nparent guide");
            assertEquals(mode == 3, messages.contains(rule));
            assertFalse(messages.stream().anyMatch(m -> m.text().contains("system-only")));
            assertEquals(mode == 3 ? 3 : 2, messages.size());
            assertEquals(Message.user("draft"), messages.getLast());
            if (mode == 3) {
                assertEquals(rule, messages.get(1));
            }
        }
    }

    @Test
    void inheritedSkillIsRecheckedAfterEstimationBeforeChildDispatch() {
        var revoked = new AtomicBoolean();
        var model = ScriptedChatModel.of(call("s", "guide"), foreground(), ModelResponse.text("done"));
        var kid = ScriptedChatModel.of();
        var target = Delegation.to(child(kid).build()).inheritUserSkills("guide")
                .authorization(a -> !revoked.get()).build();
        var spec = parent(model).skills(Skill.of("guide", "read", "secret").asUserMessage()).delegations(target).build();
        var estimated = new ArrayList<Message>();
        try (var runtime = AgentRuntime.builder().authorization(a -> true)
                .tokenBudget(TokenBudget.reserveOutput(10, (m, config, request, streaming) -> {
                    if (m == kid) {
                        estimated.addAll(request.messages());
                        revoked.set(true);
                    }
                    return 10;
                })).build()) {
            var result = runtime.run(spec, request().build());
            assertEquals(RunStatus.FAILED, result.children().getFirst().status());
        }
        assertTrue(estimated.contains(Message.user("[Skill: guide]\nsecret")));
        kid.assertExhausted();
    }

    @Test
    void missingOrSystemSkillsCannotBeExportedAndChildNameConflictsFailAtBuildTime() {
        var model = ScriptedChatModel.of();
        var skill = Skill.of("rule", "rule", "private instructions");
        var target = Delegation.to(child(model).build()).inheritUserSkills("rule").build();
        assertThrows(IllegalStateException.class, () -> parent(model).delegations(target).build());
        assertThrows(IllegalStateException.class, () -> parent(model).skills(skill).delegations(target).build());
        var colliding = Tool.define("rule", "rule", Empty.class, String.class, (ctx, args) -> "wrong");
        assertThrows(IllegalStateException.class, () -> child(model).skills(skill).tools(colliding).build());
        model.assertExhausted();
    }
}
