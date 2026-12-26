package com.non.chain.agent;

import com.non.chain.ChatResult;
import com.non.chain.ContentPart;
import com.non.chain.ImageUrlPart;
import com.non.chain.Message;
import com.non.chain.TextPart;
import com.non.chain.callback.ChainCallback;
import com.non.chain.callback.event.LlmStartEvent;
import com.non.chain.memory.ChatMemory;
import com.non.chain.memory.MessageWindowChatMemory;
import com.non.chain.skill.SkillRegistry;
import com.non.chain.tool.Tool;
import com.non.chain.tool.ToolCall;
import com.non.chain.tool.ToolRegistry;
import org.junit.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.Collectors;

import static com.non.chain.agent.AgentContextException.Code.*;
import static org.junit.Assert.*;

public class AgentTokenBudgetTest {

    @Test
    public void rejectsLongMessageAndFullSchemaBeforeDispatchInBothModes() {
        for (boolean streaming : new boolean[]{false, true}) {
            for (boolean largeSchema : new boolean[]{false, true}) {
                AtomicInteger starts = new AtomicInteger();
                AtomicInteger handler = new AtomicInteger();
                ToolRegistry tools = new ToolRegistry().register("lookup", "description")
                        .param("query", "string", largeSchema ? "schema detail ".repeat(200) : "small", true)
                        .handle(args -> {
                            handler.incrementAndGet();
                            return "reply";
                        });
                AdvancedFakeLlm llm = new AdvancedFakeLlm(100, request -> new ChatResult("unexpected", null));
                Agent agent = Agent.builder(llm, tools).tokenBudget(TokenBudget.of(20))
                        .callback(new ChainCallback() {
                            @Override
                            public void onLlmStart(LlmStartEvent event) {
                                starts.incrementAndGet();
                            }
                        }).build();
                String input = largeSchema ? "short" : "long message ".repeat(200);
                List<AgentEvent> events = new ArrayList<>();
                AgentContextException error = assertThrows(AgentContextException.class, () -> {
                    if (streaming) {
                        agent.run(input, events::add);
                    } else {
                        agent.run(input);
                    }
                });
                assertEquals(INPUT_TOKEN_BUDGET_EXCEEDED, error.code());
                assertEquals(80, error.inputLimitTokens().orElseThrow());
                assertTrue(error.estimatedInputTokens().orElseThrow() > 80);
                assertEquals(0, starts.get());
                assertEquals(0, handler.get());
                assertTrue(llm.requests.isEmpty());
                assertEquals(streaming ? 1 : 0, events.stream().filter(AgentEvent.AgentError.class::isInstance).count());
                assertFalse(events.stream().anyMatch(AgentEvent.Complete.class::isInstance));
            }
        }
    }

    @Test
    public void permitsExactInputLimitAndKeepsBudgetOnlyContentEvents() {
        AdvancedFakeLlm llm = new AdvancedFakeLlm(100, request -> new ChatResult("visible answer", "visible thinking"));
        List<AgentEvent> events = new ArrayList<>();
        Agent agent = Agent.builder(llm, new ToolRegistry())
                .tokenBudget(TokenBudget.of(20, (model, messages, tools, streaming) -> {
                    assertSame(llm, model);
                    assertTrue(streaming);
                    assertThrows(UnsupportedOperationException.class, () -> messages.add(Message.user("alias")));
                    assertThrows(UnsupportedOperationException.class, () -> tools.add(Tool.builder("alias").build()));
                    return 80;
                })).build();
        assertEquals("visible answer", agent.run("request", events::add).content());
        assertEquals(1, llm.requests.size());
        assertEquals(20, llm.requests.get(0).options.maxOutputTokens());
        assertFalse(llm.requests.get(0).options.privateContext());
        assertTrue(events.stream().anyMatch(AgentEvent.TextDelta.class::isInstance));
        assertTrue(events.stream().anyMatch(AgentEvent.ThinkingDelta.class::isInstance));
        assertEquals("visible answer", ((AgentEvent.Complete) events.get(events.size() - 1)).result().content());
    }

    @Test
    public void rejectsInvalidOrUnsupportedInputsWithFixedCodes() {
        AdvancedFakeLlm model = new AdvancedFakeLlm(100, request -> new ChatResult("unexpected", null));
        List<Message> messages = List.of(Message.user("entry"));
        assertEquals(INVALID_TOKEN_BUDGET, assertThrows(AgentContextException.class, () -> TokenBudget.of(0)).code());
        assertFailure(INVALID_TOKEN_BUDGET, model, TokenBudget.of(100), messages);
        assertFailure(CONTEXT_WINDOW_UNAVAILABLE,
                new AdvancedFakeLlm(-1, request -> new ChatResult("unexpected", null)), TokenBudget.of(1), messages);
        assertFailure(TOKEN_ESTIMATE_FAILED, model, TokenBudget.of(1, (m, p, t, s) -> -1), messages);
        assertFailure(TOKEN_ESTIMATE_FAILED, model, TokenBudget.of(1, (m, p, t, s) -> {
            throw new IllegalStateException("synthetic estimate diagnostic");
        }), messages);
        assertFailure(TOKEN_ESTIMATE_FAILED, model, TokenBudget.of(1, (m, p, t, s) ->
                Math.addExact(Long.MAX_VALUE, 1)), messages);
        assertFailure(INPUT_TOKEN_BUDGET_EXCEEDED, model, TokenBudget.of(1, (m, p, t, s) -> Long.MAX_VALUE), messages);
        assertFailure(TOKEN_ESTIMATE_FAILED, model, TokenBudget.of(1),
                List.of(Message.user(List.of(new ContentPart() {}))));
        assertFailure(TOKEN_ESTIMATE_FAILED, model, TokenBudget.of(1),
                List.of(Message.user(List.of(ImageUrlPart.of("https://example.invalid/fixture")))));
        assertFailure(TOKEN_ESTIMATE_FAILED, model, TokenBudget.of(1), List.of(new Message("alien", "data")));
        ChatResult result = Agent.builder(model, new ToolRegistry())
                .tokenBudget(TokenBudget.of(1, (m, p, t, s) -> 1)).build()
                .run(List.of(Message.user(List.of(new ContentPart() {}))));
        assertEquals("unexpected", result.content());

        FakeRunLlm oldModel = new FakeRunLlm(new ChatResult("legacy result", null));
        Agent agent = Agent.builder(oldModel, new ToolRegistry()).tokenBudget(TokenBudget.of(1)).build();
        assertEquals(MODEL_REQUEST_UNSUPPORTED, assertThrows(AgentContextException.class, () -> agent.run("hi")).code());
        AtomicInteger loads = new AtomicInteger();
        Agent privateAgent = Agent.builder(oldModel, new ToolRegistry()).contextProvider(ctx -> {
            loads.incrementAndGet();
            return ContextSnapshot.empty();
        }).build();
        assertEquals(MODEL_REQUEST_UNSUPPORTED, assertThrows(AgentContextException.class,
                () -> privateAgent.runWithContext(
                        AgentContextProviderTest.context("unsupported", ToolAuthorizationPolicy.denyAll()), "hi")).code());
        assertEquals(0, loads.get());
        assertTrue(oldModel.capturedMessages().isEmpty());
    }

    private static void assertFailure(AgentContextException.Code code, AdvancedFakeLlm model,
                                      TokenBudget budget, List<Message> messages) {
        Agent agent = Agent.builder(model, new ToolRegistry()).tokenBudget(budget).build();
        AgentContextException failure = assertThrows(AgentContextException.class, () -> agent.run(messages));
        assertEquals(code, failure.code());
        assertEquals(code.name(), failure.getMessage());
        assertNull(failure.getCause());
        assertTrue(model.requests.isEmpty());
    }

    @Test
    public void countsTextPartsAndAllFunctionAndToolProtocolFields() {
        RequestTokenEstimator estimator = DefaultRequestTokenEstimator.INSTANCE;
        String longValue = "繁體資料 token 123 ".repeat(50);
        Tool base = Tool.builder("small").build();
        long baseTool = estimator.estimate(null, List.of(), List.of(base), false);
        Tool.Builder builder = Tool.builder("small");
        List<String> enumValues = new ArrayList<>(List.of(longValue));
        Tool schema = builder.description(longValue).addProperty("label", "string", longValue, true, enumValues)
                .addProperty("items", "array", "fixture", false, longValue).build();
        long size = estimator.estimate(null, List.of(), List.of(schema), false);
        assertTrue(size > baseTool + 100);
        enumValues.clear();
        builder.addProperty("extra", "string", longValue, true);
        assertEquals(size, estimator.estimate(null, List.of(), List.of(schema), false));

        long shortText = estimator.estimate(null, List.of(Message.user(List.of(TextPart.of("short")))), List.of(), false);
        assertTrue(estimator.estimate(null, List.of(Message.user(List.of(TextPart.of(longValue)))), List.of(), false) > shortText);
        long shortCall = estimator.estimate(null, List.of(
                Message.assistantWithToolCalls("", List.of(new ToolCall("id", "name", "{}"))),
                Message.toolResult("id", "response")), List.of(), false);
        assertTrue(estimator.estimate(null, List.of(
                Message.assistantWithToolCalls("", List.of(new ToolCall(longValue, "name", "{}"))),
                Message.toolResult(longValue, "response")), List.of(), false) > shortCall + 100);
        assertTrue(estimator.estimate(null, List.of(
                Message.assistantWithToolCalls("", List.of(new ToolCall("id", longValue, longValue))),
                Message.toolResult("id", longValue)), List.of(), false) > shortCall + 100);
    }

    @Test
    public void rejectsParallelToolGrowthWithoutRepeatingHandlersOrWritingConversationTail() {
        AtomicInteger handlers = new AtomicInteger();
        ToolRegistry tools = new ToolRegistry();
        tools.register("first", "allowed").handle(args -> {
            handlers.incrementAndGet();
            return "result one";
        });
        tools.register("second", "allowed").handle(args -> {
            handlers.incrementAndGet();
            return "result two";
        });
        AtomicInteger estimates = new AtomicInteger();
        AdvancedFakeLlm llm = new AdvancedFakeLlm(100, request -> FakeRunLlm.toolCalls(
                new ToolCall("a", "first", "{}"), new ToolCall("b", "second", "{}")));
        ChatMemory memory = MessageWindowChatMemory.builder().maxMessages(10).build();
        Agent agent = Agent.builder(llm, tools).memory(memory)
                .tokenBudget(TokenBudget.of(10, (model, messages, definitions, streaming) -> {
                    estimates.incrementAndGet();
                    List<Message> results = messages.stream().filter(msg -> "tool".equals(msg.role()))
                            .collect(Collectors.toList());
                    if (results.isEmpty()) {
                        return 1;
                    }
                    assertEquals(2, results.size());
                    assertEquals("a", results.get(0).toolCallId());
                    assertEquals("b", results.get(1).toolCallId());
                    assertEquals("result one", results.get(0).content());
                    assertEquals("result two", results.get(1).content());
                    return 91;
                })).build();
        AgentRunContext context = AgentContextProviderTest.context("budget-fixture", ToolAuthorizationPolicy.allowAll());
        assertEquals(INPUT_TOKEN_BUDGET_EXCEEDED, assertThrows(AgentContextException.class,
                () -> agent.runWithContext(context, "input")).code());
        assertEquals(1, llm.requests.size());
        assertEquals(2, estimates.get());
        assertEquals(2, handlers.get());
        assertEquals(1, memory.messages().size());
        assertEquals("input", memory.messages().get(0).content());
    }

    @Test
    public void countsLiteralSpecialTokenSpellingsInOrdinaryInputAndScopedReferenceData() {
        String literal = "ordinary string with <|endoftext|> and <|fim_prefix|>";
        AdvancedFakeLlm llm = new AdvancedFakeLlm(300, request -> new ChatResult("answer", null));
        Agent agent = Agent.builder(llm, new ToolRegistry())
                .contextProvider(ctx -> ContextSnapshot.of("trusted fixture", List.of(literal)))
                .tokenBudget(TokenBudget.of(10)).build();

        assertEquals("answer", agent.run(literal).content());
        AgentRunContext context = AgentContextProviderTest.context("ordinary-text-fixture", ToolAuthorizationPolicy.denyAll());
        assertEquals("answer", agent.runWithContext(context, List.of(Message.user("visible input"))).content());

        assertEquals(2, llm.requests.size());
        assertTrue(llm.requests.get(0).contains(literal));
        assertTrue(llm.requests.get(1).contains(literal));
    }

    @Test
    public void reestimatesAfterPermissionsChangeAndKeepsPairedResult() {
        AtomicBoolean enabled = new AtomicBoolean(true);
        AtomicInteger handlers = new AtomicInteger();
        AtomicInteger requests = new AtomicInteger();
        ToolRegistry tools = new ToolRegistry().register("revocable", "fixture")
                .param("name", "string", "schema ".repeat(40), false).handle(args -> {
                    handlers.incrementAndGet();
                    enabled.set(false);
                    return "old result";
                });
        AdvancedFakeLlm llm = new AdvancedFakeLlm(100, request -> requests.getAndIncrement() == 0
                ? FakeRunLlm.toolCalls(new ToolCall("pair", "revocable", "{}"))
                : new ChatResult("done", null));
        AgentRunContext context = AgentContextProviderTest.context("dynamic-permission", request ->
                enabled.get() ? ToolAuthorizationDecision.allow() : ToolAuthorizationDecision.deny("private", "private"));
        AtomicInteger estimates = new AtomicInteger();
        Agent agent = Agent.builder(llm, tools).tokenBudget(TokenBudget.of(10, (model, messages, definitions, streaming) -> {
            if (estimates.getAndIncrement() == 0) {
                assertEquals(List.of("revocable"), definitions.stream().map(Tool::name).collect(Collectors.toList()));
            } else {
                assertTrue(definitions.isEmpty());
                assertEquals("pair", messages.get(messages.size() - 1).toolCallId());
                assertEquals("old result", messages.get(messages.size() - 1).content());
            }
            return 1;
        })).build();
        assertEquals("done", agent.runWithContext(context, "run").content());
        assertEquals(1, handlers.get());
        assertEquals(2, estimates.get());
        assertTrue(llm.requests.get(1).tools.isEmpty());
    }

    @Test
    public void countsInjectedSkillAndGraceInTheFollowingRound() {
        for (boolean skill : new boolean[]{false, true}) {
            String content = "knowledge ".repeat(100);
            SkillRegistry skills = new SkillRegistry().register("fixture_skill", "knowledge").content(content).build();
            ToolRegistry tools = new ToolRegistry();
            tools.register("small", "example").handle(args -> "short tool output");
            AdvancedFakeLlm llm = new AdvancedFakeLlm(80, false, request -> FakeRunLlm.toolCalls(
                    new ToolCall("paired", skill ? "fixture_skill" : "small", "{}")));
            Agent.Builder builder = Agent.builder(llm, tools).maxIterations(skill ? 3 : 1)
                    .tokenBudget(TokenBudget.of(10, (model, messages, definitions, streaming) -> {
                        boolean growth = messages.stream().anyMatch(message -> message.content() != null
                                && message.content().contains(skill ? content : "请立即收尾"));
                        if (growth) {
                            assertEquals("paired", messages.stream().filter(message -> "tool".equals(message.role()))
                                    .findFirst().orElseThrow().toolCallId());
                        }
                        return growth ? 71 : 1;
                    }));
            if (skill) {
                builder.skillRegistry(skills);
            }
            assertEquals(INPUT_TOKEN_BUDGET_EXCEEDED, assertThrows(AgentContextException.class,
                    () -> builder.build().run("request")).code());
            assertEquals(1, llm.requests.size());
            assertEquals(skill, llm.requests.get(0).tools.stream().anyMatch(tool -> "fixture_skill".equals(tool.name())));
        }
    }
}
