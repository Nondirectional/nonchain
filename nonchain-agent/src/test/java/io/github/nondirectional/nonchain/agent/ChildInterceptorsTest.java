package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.DelegationCatalog.DELEGATE;
import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static org.junit.jupiter.api.Assertions.*;

class ChildInterceptorsTest {
    @Test
    void parentGuardStopsDelegationBeforeSubmission() {
        for (boolean background : List.of(false, true)) {
            var model = ScriptedChatModel.of(delegate(background), ModelResponse.text("done"));
            var kid = ScriptedChatModel.of();
            var progress = new ArrayList<ChildProgress>();
            var hits = new ArrayList<String>();
            try (var runtime = AgentRuntime.builder().authorization(a -> true).beforeToolCall(a -> {
                hits.add(a.toolName());
                return false;
            }).afterToolCall((a, result) -> {
                hits.add("after");
                return result;
            }).build()) {
                var input = request().onChildProgress(progress::add).build();
                var result = runtime.run(parent(model).delegates(child(kid).build()).build(), input);
                assertTrue(result.children().isEmpty());
                assertEquals(List.of(DELEGATE), hits);
                assertEquals(List.of(), progress);
                assertEquals(new ToolResult.Denied(TOOL_DENIED), result.steps().getFirst().toolResults().getFirst().result());
                assertEquals(Message.toolResult("delegate", "TOOL_DENIED"),
                        model.calls().getLast().request().messages().getLast());
            }
            model.assertExhausted();
            kid.assertExhausted();
        }
    }

    @Test
    void malformedOrUndiscoveredActionsDoNotCreateChildren() {
        var unavailable = new io.github.nondirectional.nonchain.model.ToolCall("x", DELEGATE, "{}");
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(task("a", "blocked", "private", true),
                        task("b", "unknown", "private", false), task("c", "writer", " ", false), unavailable)),
                ModelResponse.text("done"));
        var kid = ScriptedChatModel.of();
        var spec = parent(model).delegates(child(kid).build(), target("blocked", kid).build()).build();
        var progress = new ArrayList<ChildProgress>();
        var before = new AtomicInteger();
        try (var runtime = AgentRuntime.builder().authorization(a -> !"blocked".equals(a.target().orElse(null)))
                .beforeToolCall(access -> before.incrementAndGet() > 0).build()) {
            var result = runtime.run(spec, request().onChildProgress(progress::add).build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertTrue(result.children().isEmpty());
            var invalid = new ToolResult.Denied(TOOL_TARGET_NOT_ALLOWED);
            assertEquals(List.of(invalid, invalid, new ToolResult.Failed(), invalid),
                    result.steps().getFirst().toolResults().stream().map(ToolAction::result).toList());
            assertEquals(0, before.get());
            assertTrue(progress.isEmpty());
        }
        kid.assertExhausted();
    }

    @Test
    void childGuardsAndTransformationsApplyOnlyToTheChild() {
        var model = ScriptedChatModel.of(foreground(), ModelResponse.text("final"));
        var kid = ScriptedChatModel.of(call("k", "write"), ModelResponse.text("draft"));
        var order = new ArrayList<String>();
        var tool = Tool.define("write", "write", Empty.class, String.class, (ctx, args) -> "raw");
        var target = Delegation.to(child(kid).tools(tool).build())
                .beforeToolCall(a -> order.add("child before " + a.toolName()))
                .afterToolCall((a, result) -> {
                    order.add("child after " + result.content());
                    return new ToolResult.Success("child edit");
                }).build();
        try (var runtime = AgentRuntime.builder().authorization(a -> true)
                .onToolAttempt(a -> order.add("attempt " + a.toolName()))
                .beforeToolCall(a -> order.add("parent before " + a.toolName()))
                .afterToolCall((a, result) -> {
                    order.add("parent after " + result.content());
                    return new ToolResult.Success("parent edit");
                }).build()) {
            var result = runtime.run(parent(model).delegations(target).build(), request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of("attempt " + DELEGATE, "parent before " + DELEGATE, "child before write",
                    "child after raw", "parent after draft"), order);
            assertEquals(Message.toolResult("k", "child edit"), kid.calls().getLast().request().messages().getLast());
            assertEquals(Message.toolResult("delegate", "parent edit"), model.calls().getLast().request().messages().getLast());
        }
        model.assertExhausted();
        kid.assertExhausted();
    }

    @Test
    void successfulChildPublicationRequiresCurrentRecordPermissionAfterEveryTransformation() {
        var granted = new AtomicBoolean(true);
        var hits = new AtomicInteger();
        var model = ScriptedChatModel.of(foreground(), ModelResponse.text("done"));
        var kid = ScriptedChatModel.of(ModelResponse.text("secret"));
        try (var runtime = AgentRuntime.builder().authorization(a -> a.childRunId().isEmpty() || granted.get())
                .afterToolCall((a, value) -> {
                    granted.set(false);
                    hits.incrementAndGet();
                    return value;
                }).afterToolCall((a, value) -> {
                    hits.incrementAndGet();
                    return value;
                }).build()) {
            var result = runtime.run(parent(model).delegates(child(kid).build()).build(), request().build());
            assertEquals(RunStatus.COMPLETED, result.children().getFirst().status());
            assertEquals(1, hits.get());
            assertEquals(new ToolResult.Denied(TOOL_DENIED), result.steps().getFirst().toolResults().getFirst().result());
            assertEquals(Message.toolResult("delegate", "TOOL_DENIED"),
                    model.calls().getLast().request().messages().getLast());
        }
    }
}
