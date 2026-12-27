package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class ContextCompactionTest {
    private static final SessionKey KEY = new SessionKey(new RunIdentity("tenant", "alice"), "reader", "files");
    private record Empty() {}

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(KEY.identity()).sessionId(KEY.sessionId()).input("only compare dates");
    }

    private static AgentSpec.Builder reader(ChatModel model) {
        return AgentSpec.builder().name(KEY.agentId()).model(model).instructions("trusted agent policy");
    }

    @Test
    void policyIsExplicitAndRequiresValidBoundsAndABudget() {
        var policy = ContextCompactor.incremental(ScriptedChatModel.of());
        assertThrows(NullPointerException.class, () -> ContextCompactor.incremental(null));
        assertThrows(NullPointerException.class, () -> ContextCompactor.incremental(ScriptedChatModel.of(), null));
        assertThrows(IllegalArgumentException.class, () -> policy.keepRecentTurns(-1));
        assertThrows(IllegalArgumentException.class, () -> policy.toolExcerpt(1));
        assertThrows(IllegalArgumentException.class, () -> policy.maxPasses(0));
        assertThrows(NullPointerException.class, () -> AgentRuntime.builder().contextCompactor(null));
        assertThrows(IllegalStateException.class, () -> AgentRuntime.builder().contextCompactor(policy).build());
    }

    @Test
    void trimsOnlyLowerRankedReferencesAndReusesTheSelectionWithoutReloading() {
        for (boolean fits : List.of(true, false)) {
            var loads = new AtomicInteger();
            var summary = ScriptedChatModel.of();
            var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("one", "read", "{}"))),
                    ModelResponse.text("done"));
            var tool = Tool.define("read", "read", Empty.class, String.class, (host, input) -> "ok");
            var seen = new ArrayList<ModelRequest>();
            var budget = TokenBudget.reserveOutput(1024, (m, c, r, stream) -> {
                seen.add(r);
                return !fits && r.messages().get(2).text().contains("irrelevant") ? 7169 : 7168;
            });
            var store = new InMemorySessionStore();
            try (var app = AgentRuntime.builder().tokenBudget(budget).sessionStore(store)
                    .contextCompactor(ContextCompactor.incremental(summary)).authorization(a -> true)
                    .contextProvider(host -> {
                        loads.incrementAndGet();
                        return ContextSnapshot.of("private platform", List.of("best", "second", "irrelevant"));
                    }).build()) {
                var result = app.run(reader(model).tools(tool).build(), request().build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(1, loads.get());
                assertEquals(fits ? 2 : 3, seen.size());
                assertEquals(seen.size(), result.estimates().size());
                assertTrue(seen.getFirst().messages().get(2).text().contains("irrelevant"));
                assertTrue(seen.stream().allMatch(ModelRequest::privateContext));
                assertEquals(2, model.callCount());
                for (var call : model.calls()) {
                    var messages = call.request().messages();
                    assertTrue(messages.getFirst().text().startsWith("private platform"));
                    assertEquals(Message.system("trusted agent policy"), messages.get(1));
                    assertEquals(Message.user("[Host reference data]\n" + (fits
                            ? "[\"best\",\"second\",\"irrelevant\"]" : "[\"best\",\"second\"]")), messages.get(2));
                    assertEquals(Message.user("only compare dates"), messages.get(3));
                    assertEquals(List.of(tool.schema()), call.request().tools());
                }
                assertEquals(4, store.load(KEY).transcript().entries().size());
                summary.assertExhausted();
            }
        }
    }

    @Test
    void summaryAfterAnInsufficientExcerptReadsTheOriginalAndKeepsShortReceipts() {
        var raw = "secret-start " + "deep-source ".repeat(300) + " secret-end";
        var shortText = "📅".repeat(32);
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("a", "long_text", "{}"),
                new ToolCall("b", "short_text", "{}"))), ModelResponse.text("answer"));
        var summary = ScriptedChatModel.of(ModelResponse.text("digest"));
        var spec = reader(model).tools(
                Tool.define("long_text", "first", Empty.class, String.class, (ctx, args) -> raw),
                Tool.define("short_text", "second", Empty.class, String.class, (ctx, args) -> shortText)).build();
        var seen = new ArrayList<ModelRequest>();
        var budget = TokenBudget.reserveOutput(1024, (m, c, r, stream) -> {
            if (m == summary) {
                return 5000;
            }
            seen.add(r);
            var messages = r.messages();
            if (messages.contains(Message.toolResult("a", raw))) {
                return 12000;
            }
            return messages.stream().anyMatch(msg -> msg.text().contains("excerpt")) ? 8000 : 2000;
        });
        try (var app = AgentRuntime.builder().tokenBudget(budget).authorization(a -> true)
                .contextCompactor(ContextCompactor.incremental(summary).toolExcerpt(6)).build()) {
            var result = app.run(spec, request().build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(List.of(2000L, 12000L, 8000L, 2000L),
                    result.estimates().stream().map(TokenEstimate::inputTokens).toList());
            assertEquals(1, summary.callCount());
            var data = summary.calls().getFirst().request().messages().getLast().text();
            assertTrue(data.contains(raw));
            assertFalse(data.contains("excerpt"));
            assertEquals(Message.toolResult("b", shortText), seen.get(2).messages().getLast());
            var sent = model.calls().getLast().request().messages();
            assertEquals(Message.toolResult("b", shortText), sent.getLast());
            assertTrue(sent.contains(Message.toolResult("a", "[result summarized]")));
            assertTrue(sent.stream().anyMatch(msg -> msg.text().contains("digest")));
            assertEquals(2, model.callCount());
        }
    }

    @Test
    void completeToolGroupsKeepUnicodeEndsSkillSteeringAndWrapUpInOrder() {
        for (boolean stream : List.of(false, true)) {
            var summary = ScriptedChatModel.of();
            var streamText = new StringBuilder();
            var input = request();
            if (stream) {
                input.onText(streamText::append);
            }
            var work = new ArrayDeque<Runnable>();
            var handles = new ArrayList<RunHandle>();
            var store = new InMemorySessionStore();
            var reads = new AtomicInteger();
            var raw = "📅始" + "重复".repeat(400) + "终📆";
            var call = ModelResponse.tools(List.of(new ToolCall("a", "read", "{}"), new ToolCall("b", "brief", "{}"),
                    new ToolCall("c", "hidden", "{}")));
            var model = ScriptedChatModel.of(call, ModelResponse.text("answer"));
            var read = Tool.define("read", "read", Empty.class, String.class, (ctx, ignored) -> {
                reads.incrementAndGet();
                return raw;
            });
            var spec = reader(model).maxSteps(1).graceTurns(1).tools(read)
                    .skills(Skill.of("brief", "help", "private skill")).build();
            var attempts = new ArrayList<List<Message>>();
            var budget = TokenBudget.reserveOutput(1024, (m, c, r, streaming) -> {
                var messages = r.messages();
                attempts.add(messages);
                if (messages.stream().noneMatch(msg -> msg.role() == Message.Role.TOOL)) {
                    return 100;
                }
                return messages.stream().anyMatch(msg -> msg.text().contains(raw)) ? 9000 : 7168;
            });
            var compact = ContextCompactor.incremental(summary).toolExcerpt(4);
            try (var app = AgentRuntime.builder().tokenBudget(budget).contextCompactor(compact)
                    .contextProvider(ctx -> ContextSnapshot.of("platform", List.of("reference")))
                    .maxParallelTools(3).authorization(a -> true).sessionStore(store).executor(work::add).build()) {
                var handle = app.start(spec, input.build(), event -> {
                    if (event instanceof RunEvent.StepFinished done && done.number() == 1) {
                        handles.getFirst().steer("follow-up");
                    }
                });
                handles.add(handle);
                work.remove().run();
                var result = handle.await();
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(List.of(100L, 9000L, 9000L, 7168L),
                        result.estimates().stream().map(TokenEstimate::inputTokens).toList());
                assertEquals(4, attempts.size());
                assertEquals(1, reads.get());
                assertEquals(2, model.callCount());
                assertEquals(stream ? "answer" : "", streamText.toString());
                assertEquals(Message.user("[Host reference data]\n[\"reference\"]"), attempts.get(1).get(2));
                assertEquals(Message.toolResult("a", raw), attempts.get(2).get(4));
                assertEquals(List.of(Message.system("platform"), Message.system("trusted agent policy"),
                        Message.user("only compare dates"), call.asMessage(),
                        Message.toolResult("a", "📅始\n[… excerpt …]\n终📆"),
                        Message.toolResult("b", "Skill brief 已加载"), Message.toolResult("c", "TOOL_NOT_AVAILABLE"),
                        Message.system("private skill"), Message.user("follow-up"),
                        Message.user("已达轮数上限，请立即收尾输出最终结果。")), model.calls().getLast().request().messages());
                assertEquals(List.of(Message.user("only compare dates"), call.asMessage(),
                        Message.toolResult("a", raw), Message.toolResult("b", "Skill brief 已加载"),
                        Message.toolResult("c", "TOOL_NOT_AVAILABLE"), Message.user("follow-up"), Message.assistant("answer")),
                        store.load(KEY).transcript().entries());
                summary.assertExhausted();
            }
        }
    }
}
