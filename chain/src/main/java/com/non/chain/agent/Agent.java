package com.non.chain.agent;

import com.non.chain.ChatChunk;
import com.non.chain.ChatResult;
import com.non.chain.Message;
import com.non.chain.OutputFormat;
import com.non.chain.callback.ChainCallback;
import com.non.chain.callback.ChainCallbackUtil;
import com.non.chain.callback.ChainContext;
import com.non.chain.callback.ChainTrace;
import com.non.chain.callback.CompositeCallback;
import com.non.chain.callback.event.LlmCompleteEvent;
import com.non.chain.callback.event.LlmErrorEvent;
import com.non.chain.callback.event.LlmStartEvent;
import com.non.chain.callback.event.TokenUsage;
import com.non.chain.callback.event.ToolCompleteEvent;
import com.non.chain.callback.event.ToolErrorEvent;
import com.non.chain.callback.event.ToolStartEvent;
import com.non.chain.memory.ChatMemory;
import com.non.chain.provider.LLM;
import com.non.chain.skill.SkillDefinition;
import com.non.chain.skill.SkillRegistry;
import com.non.chain.tool.Tool;
import com.non.chain.tool.ToolCall;
import com.non.chain.tool.ToolRegistry;
import com.non.chain.trace.RecordingCallback;
import com.non.chain.trace.SpanAttributes;
import com.non.chain.trace.SpanContext;
import com.non.chain.trace.TraceRuntimeIds;
import com.non.chain.trace.Tracer;
import com.non.chain.trace.TraceStore;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ForkJoinPool;
import java.util.function.Consumer;
import java.util.function.Function;
import java.util.function.Supplier;

/**
 * Agent：LLM + 工具循环
 *
 * <p>核心循环：发送消息+工具给 LLM → 检查工具调用 → 执行工具 → 追加结果 → 继续，
 * 直到模型不再调用工具或达到最大迭代次数。</p>
 *
 * <pre>{@code
 * Agent agent = Agent.builder(llm, toolRegistry)
 *     .systemPrompt("你是一个助手")
 *     .maxIterations(10)
 *     .callback(new LoggingCallback())
 *     .build();
 *
 * ChatResult result = agent.run("北京天气怎么样？");
 * System.out.println(result.content());
 * }</pre>
 */
public class Agent {

    private static final int DEFAULT_MAX_ITERATIONS = 10;
    /** D9 graceful grace turns 默认值;Builder.graceTurns(0) 可禁用(回退 0.9.0 硬截断抛异常) */
    private static final int DEFAULT_GRACE_TURNS = 3;

    private final LLM llm;
    private final ToolRegistry toolRegistry;
    private final String systemPrompt;
    private final int maxIterations;
    private final int graceTurns;
    private final ChainCallback callback;
    private final ChatMemory memory;
    private final ContextProvider contextProvider;
    private final TokenBudget tokenBudget;
    private final Executor executor;
    private final List<BeforeToolCall> beforeInterceptors;
    private final List<AfterToolCall> afterInterceptors;
    private final SubAgentExposureMode subAgentExposureMode;
    private final boolean subAgent;

    /** skill 注册中心;null = 无 skill(行为与 0.10.0 一致)。 */
    private final SkillRegistry skillRegistry;
    /** skill 被点选后注入知识的消息角色。 */
    private final SkillInjectionMode skillInjectionMode;

    // ---- 后台子代理配置(D4)----
    private final ExecutorService backgroundExecutor;
    private final int maxBackgroundRunning;
    private final int spawnCeiling;
    private final long awaitTimeoutMs;

    // ---- steer(D6):null = 未启用(顶层/前台);非 null = 子代理实例,支持运行中注入 ----
    private final BlockingQueue<String> pendingSteers;

    // ---- 执行链路遥测（trace 录制，可空；null = 未启用 = 零开销零行为变化） ----
    private final Tracer tracer;
    private final RecordingCallback recordingCallback;
    /** SubAgent 全树下钻时注入的父 span context（边界1）；顶层 Agent 为 null。 */
    private final SpanContext parentSpanContext;

    private Agent(Builder builder) {
        this.llm = builder.llm;
        this.toolRegistry = builder.toolRegistry;
        this.systemPrompt = builder.systemPrompt;
        this.maxIterations = builder.maxIterations;
        this.graceTurns = builder.graceTurns;
        this.callback = builder.callback;
        this.memory = builder.memory;
        this.contextProvider = builder.contextProvider;
        this.tokenBudget = builder.tokenBudget;
        this.executor = builder.executor;
        this.beforeInterceptors = Collections.unmodifiableList(new ArrayList<>(builder.beforeInterceptors));
        this.afterInterceptors = Collections.unmodifiableList(new ArrayList<>(builder.afterInterceptors));
        this.subAgentExposureMode = builder.subAgentExposureMode;
        this.subAgent = builder.subAgent;
        this.skillRegistry = builder.skillRegistry;
        this.skillInjectionMode = builder.skillInjectionMode;
        this.backgroundExecutor = builder.backgroundExecutor;
        this.maxBackgroundRunning = builder.maxBackgroundRunning;
        this.spawnCeiling = builder.spawnCeiling != null ? builder.spawnCeiling
                : maxIterations * maxBackgroundRunning * 2;
        this.awaitTimeoutMs = builder.awaitTimeoutMs;
        this.pendingSteers = builder.pendingSteers;
        this.tracer = builder.tracer;
        this.recordingCallback = builder.recordingCallback;
        this.parentSpanContext = builder.parentSpanContext;
    }

    public static Builder builder(LLM llm, ToolRegistry toolRegistry) {
        return new Builder(llm, toolRegistry);
    }

    /**
     * 运行中注入消息(D6 steer)。仅后台子代理支持(pendingSteers 非空);
     * 顶层/前台 Agent 调用抛 UnsupportedOperationException。
     *
     * <p>注入的消息在子代理下一轮 LLM 调用前作为 user message 加入对话(非即时中断)。</p>
     *
     * @param message 转向消息
     */
    public void steer(String message) {
        if (pendingSteers == null) {
            throw new UnsupportedOperationException("steer 仅支持后台子代理");
        }
        if (message != null && !message.isBlank()) {
            pendingSteers.add(message);
        }
    }

    /**
     * 简单查询入口：legacy 无上下文模式（行为与改动前一致）。
     */
    public ChatResult run(String query) {
        return runTopLevel(null, null, model -> runQuery(null, query, null, model));
    }

    /**
     * 多轮对话入口：legacy 无上下文模式。
     */
    public ChatResult run(List<Message> messages) {
        return runMessages(null, messages, null);
    }

    /**
     * 流式查询入口：legacy 无上下文模式。
     */
    public ChatResult run(String query, Consumer<AgentEvent> eventConsumer) {
        return runTopLevel(null, eventConsumer, model -> runQuery(null, query, eventConsumer, model));
    }

    /**
     * 流式多轮对话入口：legacy 无上下文模式。
     */
    public ChatResult run(List<Message> messages, Consumer<AgentEvent> eventConsumer) {
        return runMessages(null, messages, eventConsumer);
    }

    /**
     * 带宿主运行上下文的简单查询入口；context 为 null 时 fail-fast。
     *
     * <p>使用独立方法名而非新增 {@code run(null, callback)} 重载，避免已有合法调用产生重载歧义。</p>
     */
    public ChatResult runWithContext(AgentRunContext context, String query) {
        if (context == null) {
            throw new IllegalArgumentException("AgentRunContext 不能为空");
        }
        return runTopLevel(context, null, model -> runQuery(context, query, null, model));
    }

    /** 带宿主运行上下文的多轮对话入口；context 为 null 时 fail-fast。 */
    public ChatResult runWithContext(AgentRunContext context, List<Message> messages) {
        if (context == null) {
            throw new IllegalArgumentException("AgentRunContext 不能为空");
        }
        return runMessages(context, messages, null);
    }

    /** 带宿主运行上下文的流式查询入口；context 为 null 时 fail-fast。 */
    public ChatResult runWithContext(AgentRunContext context, String query, Consumer<AgentEvent> eventConsumer) {
        if (context == null) {
            throw new IllegalArgumentException("AgentRunContext 不能为空");
        }
        return runTopLevel(context, eventConsumer, model -> runQuery(context, query, eventConsumer, model));
    }

    /** 带宿主运行上下文的流式多轮对话入口；context 为 null 时 fail-fast。 */
    public ChatResult runWithContext(AgentRunContext context, List<Message> messages,
                                     Consumer<AgentEvent> eventConsumer) {
        if (context == null) {
            throw new IllegalArgumentException("AgentRunContext 不能为空");
        }
        return runMessages(context, messages, eventConsumer);
    }

    private ChatResult runMessages(AgentRunContext context, List<Message> messages,
                                   Consumer<AgentEvent> eventConsumer) {
        if (context != null && contextProvider != null) {
            Objects.requireNonNull(messages, "messages");
            return runTopLevel(context, eventConsumer,
                    model -> doRunWithLoop(context, new ArrayList<>(messages), eventConsumer, model));
        }
        List<Message> messageCopy = new ArrayList<>(messages);
        return runTopLevel(context, eventConsumer,
                model -> doRunWithLoop(context, messageCopy, eventConsumer, model));
    }

    private ChatResult runQuery(AgentRunContext context, String query, Consumer<AgentEvent> eventConsumer,
                                RunModelContext model) {
        List<Message> messages = new ArrayList<>();
        if (memory == null) {
            if (systemPrompt != null && !systemPrompt.isBlank()) {
                messages.add(Message.system(systemPrompt));
            }
            messages.add(Message.user(query));
            return doRunWithLoop(context, messages, eventConsumer, model);
        }
        memory.add(Message.user(query));
        if (systemPrompt != null && !systemPrompt.isBlank()) {
            messages.add(Message.system(systemPrompt));
        }
        List<Message> history = memory.messages();
        int historyEnd = messages.size() + history.size();
        messages.addAll(history);
        ChatResult result = doRunWithLoop(context, messages, eventConsumer, model);
        // 同步新消息（assistant + tool results）到 memory
        for (int i = historyEnd; i < messages.size(); i++) {
            memory.add(messages.get(i));
        }
        return result;
    }

    private ChatResult runTopLevel(AgentRunContext context, Consumer<AgentEvent> events,
                                   Function<RunModelContext, ChatResult> execution) {
        boolean privateContext = context != null && contextProvider != null;
        RunModelContext model = tokenBudget == null && !privateContext ? RunModelContext.LEGACY
                : new RunModelContext(tokenBudget, privateContext, null);
        return runInternal(model, events, () -> {
            model.requireSupported(llm);
            return execution.apply(privateContext ? model.load(contextProvider, context) : model);
        });
    }

    private ChatResult runInternal(RunModelContext model, Consumer<AgentEvent> events,
                                   Supplier<ChatResult> execution) {
        try {
            ChatResult result = runWithTrace(model.privateContext(), execution);
            if (model.privateContext() && events != null) {
                AgentEvent.Complete complete = new AgentEvent.Complete(completionMetadata(result));
                try {
                    events.accept(complete);
                } catch (Exception | Error ignored) {
                    // A terminal observer cannot change the result of the completed run.
                }
            }
            return result;
        } catch (AgentContextException failure) {
            if (model.advanced()) {
                emitRequestFailure(events, failure);
            }
            throw failure;
        } catch (Exception | Error failure) {
            if (model.privateContext()) {
                AgentContextException safe = new AgentContextException(AgentContextException.Code.RUN_FAILED);
                emitRequestFailure(events, safe);
                throw safe;
            }
            throw failure;
        }
    }

    private static void emitRequestFailure(Consumer<AgentEvent> events, AgentContextException failure) {
        if (events != null) {
            try {
                AgentContextException metadata = failure.copy();
                TraceRuntimeIds.find(failure).ifPresent(id -> TraceRuntimeIds.attach(metadata, id));
                events.accept(new AgentEvent.AgentError(metadata));
            } catch (Exception | Error ignored) {
                // A failing observer must not replace the fixed request failure.
            }
        }
    }

    private ChatResult runWithTrace(boolean privateContext, Supplier<ChatResult> execution) {
        String previousTrace = privateContext ? ChainTrace.get() : null;
        ChainTrace.set(ChainTrace.generate());
        try {
            if (tracer == null) {
                return executeRun(privateContext, execution);
            }
            // The run span covers model execution and memory writes.
            Tracer.ScopedSpan rootSpan = parentSpanContext != null
                    ? tracer.startChild(parentSpanContext, SpanAttributes.SpanType.AGENT_RUN, "agent")
                    : tracer.startSpan(SpanAttributes.SpanType.AGENT_RUN, "agent");
            try {
                if (!privateContext) {
                    rootSpan.putAttribute(SpanAttributes.SYSTEM_PROMPT, systemPrompt);
                }
                rootSpan.putAttribute(SpanAttributes.MAX_ITERATIONS, maxIterations);
                try {
                    ChatResult result = execution.get();
                    return result.withRuntimeId(rootSpan.runtimeId());
                } catch (Exception | Error failure) {
                    if (privateContext) {
                        AgentContextException safe = AgentContextException.sanitizedRunFailure(failure);
                        rootSpan.markError(safe);
                        TraceRuntimeIds.attach(safe, rootSpan.runtimeId());
                        throw safe;
                    }
                    rootSpan.markError(failure);
                    TraceRuntimeIds.attach(failure, rootSpan.runtimeId());
                    throw failure;
                }
            } finally {
                rootSpan.close();
            }
        } finally {
            if (previousTrace == null) {
                ChainTrace.clear();
            } else {
                ChainTrace.set(previousTrace);
            }
        }
    }

    private static ChatResult executeRun(boolean privateContext, Supplier<ChatResult> execution) {
        try {
            return execution.get();
        } catch (Exception | Error failure) {
            if (privateContext) {
                throw AgentContextException.sanitizedRunFailure(failure);
            }
            throw failure;
        }
    }

    private ChatResult completeResult(ChatResult result, Consumer<AgentEvent> events) {
        ChatResult completedResult = result.withContextWindow(llm.contextWindow());
        if (events != null) {
            events.accept(new AgentEvent.Complete(completedResult));
        }
        return completedResult;
    }

    private static ChatResult completionMetadata(ChatResult result) {
        TokenUsage usage = result.tokenUsage();
        TokenUsage metadata = usage == null ? null
                : new TokenUsage(usage.promptTokens(), usage.completionTokens(), usage.totalTokens());
        return new ChatResult(null, null, List.of(), metadata, null, result.contextWindow());
    }

    private ChatResult doRunWithLoop(AgentRunContext context, List<Message> messages,
                                     Consumer<AgentEvent> roundEvents, RunModelContext model) {
        boolean observeContent = !model.privateContext();
        Consumer<AgentEvent> eventConsumer = observeContent ? roundEvents : null;
        RunAuthorization auth = context != null ? new RunAuthorization(context) : null;
        String traceId = ChainTrace.get();

        // D9 graceful:循环上界 = maxIterations + graceTurns(顶层和子代理统一,关键点1)
        // graceTurns=0 时回退 0.9.0 硬截断(抛异常)
        int hardLimit = maxIterations;
        int totalLimit = maxIterations + graceTurns;
        SubAgentStatus finalStatus = SubAgentStatus.COMPLETED;
        ChatResult lastResult = null;

        // D2:后台管理器绑定本次 run()。无子代理时 join/awaitAll 都是空操作,零开销。
        BackgroundSubAgentManager bgManager = new BackgroundSubAgentManager(
                this, maxBackgroundRunning, spawnCeiling, backgroundExecutor, eventConsumer, awaitTimeoutMs,
                traceId, auth, model, roundEvents != null);
        String parentRunId = tracer != null ? traceId : traceId;  // run() 标识
        // legacy 内部路径保持原有「循环外解析一次工具列表」语义
        List<Tool> legacyTools = auth == null ? resolveToolsForCurrentExposureMode(null) : null;

        try {
            for (int round = 0; round < totalLimit; round++) {
                model.checkActive();
                // 每轮重新计算发现允许快照（策略 Pure/幂等，动态授权按轮生效）
                List<Tool> tools = auth != null ? resolveToolsForCurrentExposureMode(auth) : legacyTools;
                // D9:到达 hardLimit 时自动注入"收尾"消息(grace 阶段开始)
                if (round == hardLimit && graceTurns > 0) {
                    String wrapUp = "已达轮数上限,请立即收尾输出最终结果。";
                    if (pendingSteers != null) {
                        pendingSteers.add(wrapUp);
                    } else {
                        messages.add(Message.user(wrapUp));
                    }
                    finalStatus = SubAgentStatus.STEERED;
                }

                // D6 steer 检查点:每轮 LLM 调用前 drain pendingSteers(仅子代理实例)
                if (pendingSteers != null) {
                    String steer;
                    while ((steer = pendingSteers.poll()) != null) {
                        messages.add(Message.user(steer));
                    }
                }

                if (roundEvents != null) {
                    roundEvents.accept(new AgentEvent.RoundStart(round + 1));
                }

                List<Message> prepared = model.advanced() ? model.prepare(llm, messages) : null;
                List<Tool> requestTools = model.advanced() ? List.copyOf(tools) : tools;
                if (model.advanced()) {
                    model.checkBudget(llm, prepared, requestTools, roundEvents != null);
                }

                // Content spans are limited to runs that allow content observation.
                final Tracer.ScopedSpan llmSpan = observeContent && tracer != null
                        ? tracer.startSpan(SpanAttributes.SpanType.LLM, "llm") : null;
                try {
                    List<Message> observedMessages = messages;
                    if (observeContent) {
                        if (model.advanced()) {
                            observedMessages = RunModelContext.snapshotTranscript(messages);
                        }
                        callback.onLlmStart(new LlmStartEvent(traceId, observedMessages, requestTools));
                    }
                    ChatResult result;
                    long start = System.currentTimeMillis();
                    try {
                        Consumer<ChatChunk> chunks = roundEvents == null ? null
                                : observeContent ? chunk -> emitChunk(roundEvents, chunk) : chunk -> {};
                        if (model.advanced()) {
                            result = executeAdvancedRequest(model, prepared, requestTools, chunks);
                        } else {
                            List<Message> requestMessages = llm.prepareMessages(messages);
                            result = chunks == null ? llm.chat(requestMessages, tools)
                                    : llm.streamChat(requestMessages, tools, OutputFormat.TEXT, chunks);
                        }
                        if (observeContent) {
                            long latencyMs = System.currentTimeMillis() - start;
                            callback.onLlmComplete(new LlmCompleteEvent(traceId, result, null, latencyMs));
                        }
                    } catch (Exception e) {
                        if (observeContent) {
                            long latencyMs = System.currentTimeMillis() - start;
                            callback.onLlmError(new LlmErrorEvent(traceId, observedMessages, requestTools, e, latencyMs));
                            if (llmSpan != null) {
                                llmSpan.markError(e);
                            }
                            if (roundEvents != null && !(model.advanced() && e instanceof AgentContextException)) {
                                roundEvents.accept(new AgentEvent.AgentError(e));
                            }
                        }
                        throw e;
                    }
                    model.checkActive();
                    messages.add(result.toMessage());
                    lastResult = result;

                    if (roundEvents != null) {
                        roundEvents.accept(new AgentEvent.RoundEnd(round + 1));
                    }

                    if (!result.hasToolCalls()) {
                        // 准备 Complete:D3 强制等待所有后台完成或超时；scoped 隐式投递按原目标最新策略过滤
                        JoinResult jr = bgManager.hasRunning()
                                ? bgManager.awaitAll(awaitTimeoutMs, auth)
                                : bgManager.joinCompleted(auth);
                        if (jr.hasUnconsumed()) {
                            messages.add(jr.mergedMessage());  // 注入后台结果,让 LLM 再看一轮
                            continue;
                        }
                        // 真正 Complete:无遗留后台
                        return completeResult(result, eventConsumer);
                    }

                    List<ToolCall> toolCalls = result.toolCalls();
                    boolean parallel = toolCalls.size() > 1 && executor != null;
                    final Message assistantMessage = result.toMessage();
                    final String runId = parentRunId;

                    if (auth == null) {
                        // legacy 路径保持原有代码顺序与线程语义（工具结果顺序、ToolStart 位置不变）
                        if (parallel) {
                            final List<Message> parentSnapshot = List.copyOf(messages);
                            final SpanContext llmCtx = observeContent && tracer != null ? Tracer.current() : null;
                            List<ToolCall> realToolCalls = new ArrayList<>();
                            for (ToolCall tc : toolCalls) {
                                if (skillRegistry != null && skillRegistry.contains(tc.name())) {
                                    DispatchResult dr = executeSkill(null, tc, traceId, eventConsumer, model);
                                    messages.add(Message.toolResult(tc.id(), dr.toolResultText));
                                    messages.addAll(dr.extraMessages);
                                } else {
                                    realToolCalls.add(tc);
                                }
                            }
                            if (!realToolCalls.isEmpty()) {
                                @SuppressWarnings("unchecked")
                                CompletableFuture<String>[] futures = new CompletableFuture[realToolCalls.size()];
                                for (int i = 0; i < realToolCalls.size(); i++) {
                                    ToolCall tc = realToolCalls.get(i);
                                    if (eventConsumer != null) {
                                        eventConsumer.accept(new AgentEvent.ToolStart(tc.name(), tc.arguments()));
                                    }
                                    final ToolCall finalTc = tc;
                                    futures[i] = CompletableFuture.supplyAsync(
                                            () -> executeWithToolSpan(null, finalTc, llmCtx, assistantMessage,
                                                    parentSnapshot, traceId, runId, bgManager, eventConsumer).result,
                                            executor)
                                            .whenComplete((output, err) -> {
                                                if (eventConsumer != null) {
                                                    eventConsumer.accept(new AgentEvent.ToolEnd(finalTc.name(),
                                                            err != null ? "工具执行失败: " + err.getMessage() : output));
                                                }
                                            });
                                }
                                CompletableFuture.allOf(futures).join();
                                for (int i = 0; i < realToolCalls.size(); i++) {
                                    try {
                                        messages.add(Message.toolResult(realToolCalls.get(i).id(), futures[i].get()));
                                    } catch (Exception e) {
                                        messages.add(Message.toolResult(realToolCalls.get(i).id(), "工具执行失败: " + e.getMessage()));
                                    }
                                }
                            }
                        } else {
                            final List<Message> parentSnapshot = List.copyOf(messages);
                            for (ToolCall tc : toolCalls) {
                                if (skillRegistry != null && skillRegistry.contains(tc.name())) {
                                    DispatchResult dr = executeSkill(null, tc, traceId, eventConsumer, model);
                                    messages.add(Message.toolResult(tc.id(), dr.toolResultText));
                                    messages.addAll(dr.extraMessages);
                                    continue;
                                }
                                if (eventConsumer != null) {
                                    eventConsumer.accept(new AgentEvent.ToolStart(tc.name(), tc.arguments()));
                                }
                                String output = executeWithToolSpan(null, tc, null, assistantMessage, parentSnapshot,
                                        traceId, runId, bgManager, eventConsumer).result;
                                if (eventConsumer != null) {
                                    eventConsumer.accept(new AgentEvent.ToolEnd(tc.name(), output));
                                }
                                messages.add(Message.toolResult(tc.id(), output));
                            }
                        }
                    } else {
                        // scoped：按原模型 toolCall 顺序组装结果；被拒调用只有 ToolDenied，无 ToolStart/ToolEnd。
                        java.util.Map<String, String> toolResultTexts = new java.util.LinkedHashMap<>();
                        List<Message> skillExtras = new ArrayList<>();
                        List<ToolCall> executableCalls = new ArrayList<>();
                        for (ToolCall tc : toolCalls) {
                            String code = preCheckExecution(auth, tc, bgManager);
                            if (code != null) {
                                String denial = recordDenial(tc, code, traceId, eventConsumer,
                                        skillRegistry != null && skillRegistry.contains(tc.name()), true, observeContent);
                                toolResultTexts.put(tc.id(), denial);
                            } else {
                                executableCalls.add(tc);
                            }
                        }

                        if (parallel) {
                            final List<Message> parentSnapshot = List.copyOf(messages);
                            final SpanContext llmCtx = observeContent && tracer != null ? Tracer.current() : null;
                            List<ToolCall> realToolCalls = new ArrayList<>();
                            for (ToolCall tc : executableCalls) {
                                if (skillRegistry != null && skillRegistry.contains(tc.name())) {
                                    DispatchResult dr = executeSkill(auth, tc, traceId, eventConsumer, model);
                                    toolResultTexts.put(tc.id(), dr.toolResultText);
                                    skillExtras.addAll(dr.extraMessages);
                                } else {
                                    realToolCalls.add(tc);
                                }
                            }
                            if (!realToolCalls.isEmpty()) {
                                @SuppressWarnings("unchecked")
                                CompletableFuture<ToolOutcome>[] futures = new CompletableFuture[realToolCalls.size()];
                                for (int i = 0; i < realToolCalls.size(); i++) {
                                    final ToolCall finalTc = realToolCalls.get(i);
                                    futures[i] = CompletableFuture.supplyAsync(
                                            () -> {
                                                String prevTrace = ChainTrace.get();
                                                if (traceId != null) {
                                                    ChainTrace.set(traceId);
                                                }
                                                try {
                                                    return executeWithToolSpan(auth, finalTc, llmCtx, assistantMessage,
                                                            parentSnapshot, traceId, runId, bgManager, eventConsumer);
                                                } finally {
                                                    if (prevTrace != null) {
                                                        ChainTrace.set(prevTrace);
                                                    } else {
                                                        ChainTrace.clear();
                                                    }
                                                }
                                            },
                                            executor)
                                            .whenComplete((outcome, err) -> {
                                                if (eventConsumer != null) {
                                                    if (err != null) {
                                                        eventConsumer.accept(new AgentEvent.ToolEnd(finalTc.name(),
                                                                "工具执行失败: " + err.getMessage()));
                                                    } else if (outcome != null && !outcome.denied) {
                                                        eventConsumer.accept(new AgentEvent.ToolEnd(finalTc.name(),
                                                                outcome.result));
                                                    }
                                                }
                                            });
                                }
                                CompletableFuture.allOf(futures).join();
                                for (int i = 0; i < realToolCalls.size(); i++) {
                                    String id = realToolCalls.get(i).id();
                                    try {
                                        toolResultTexts.put(id, futures[i].get().result);
                                    } catch (Exception e) {
                                        toolResultTexts.put(id, "工具执行失败: " + e.getMessage());
                                    }
                                }
                            }
                        } else {
                            final List<Message> parentSnapshot = List.copyOf(messages);
                            for (ToolCall tc : executableCalls) {
                                if (skillRegistry != null && skillRegistry.contains(tc.name())) {
                                    DispatchResult dr = executeSkill(auth, tc, traceId, eventConsumer, model);
                                    toolResultTexts.put(tc.id(), dr.toolResultText);
                                    skillExtras.addAll(dr.extraMessages);
                                    continue;
                                }
                                ToolOutcome outcome = executeWithToolSpan(auth, tc, null, assistantMessage, parentSnapshot,
                                        traceId, runId, bgManager, eventConsumer);
                                toolResultTexts.put(tc.id(), outcome.result);
                                if (eventConsumer != null && !outcome.denied) {
                                    eventConsumer.accept(new AgentEvent.ToolEnd(tc.name(), outcome.result));
                                }
                            }
                        }
                        for (ToolCall tc : toolCalls) {
                            String text = toolResultTexts.get(tc.id());
                            if (text != null) {
                                messages.add(Message.toolResult(tc.id(), text));
                            }
                        }
                        messages.addAll(skillExtras);
                    }
                } finally {
                    if (llmSpan != null) {
                        llmSpan.close();
                    }
                }

                // D3 轮末 join:把已完成的后台结果注入(死循环防护:只注入已完成,不 spawn)
                JoinResult jr = bgManager.joinCompleted(auth);
                if (!jr.isEmpty()) {
                    messages.add(jr.mergedMessage());
                }
            }

            // 循环耗尽(hardLimit + graceTurns 用尽)
            if (graceTurns == 0) {
                // 0.9.0 硬截断语义:抛异常
                AgentException ex = new AgentException("超出最大迭代次数: " + maxIterations);
                if (eventConsumer != null) {
                    eventConsumer.accept(new AgentEvent.AgentError(ex));
                }
                throw ex;
            }
            // graceful 硬中断:返回部分结果(不抛异常,D9)
            // 背景任务如有遗留,先 awaitAll
            if (bgManager.hasRunning()) {
                JoinResult jr = bgManager.awaitAll(awaitTimeoutMs, auth);
                if (jr.hasUnconsumed() && lastResult != null) {
                    // 已耗尽循环,无法再 continue;合并结果追加到最终文本
                }
            }
            finalStatus = SubAgentStatus.ABORTED;
            if (lastResult != null) {
                return completeResult(lastResult, eventConsumer);
            }
            // 兜底
            return new ChatResult("(已达最大轮数,无输出)", null, null, null, null)
                    .withContextWindow(llm.contextWindow());
        } finally {
            // D2:run() 结束清理后台任务
            bgManager.close();
        }
    }

    private ChatResult executeAdvancedRequest(RunModelContext model, List<Message> messages, List<Tool> tools,
                                              Consumer<ChatChunk> chunks) {
        model.checkActive();
        try {
            return Objects.requireNonNull(llm.executeAgentRequest(messages, tools, model.options(), chunks));
        } catch (AgentContextException failure) {
            throw model.privateContext() ? failure.copy() : failure;
        } catch (Exception | Error failure) {
            if (model.privateContext()) {
                throw new AgentContextException(AgentContextException.Code.MODEL_REQUEST_FAILED);
            }
            throw failure;
        }
    }

    private static void emitChunk(Consumer<AgentEvent> events, ChatChunk chunk) {
        if (chunk.hasContent()) {
            events.accept(new AgentEvent.TextDelta(chunk.deltaContent()));
        }
        if (chunk.hasThinking()) {
            events.accept(new AgentEvent.ThinkingDelta(chunk.deltaThinking()));
        }
        if (chunk.hasToolCalls()) {
            for (ChatChunk.DeltaToolCall call : chunk.deltaToolCalls()) {
                events.accept(new AgentEvent.ToolCallDelta(call.index(), call.id(), call.name(), call.argumentsDelta()));
            }
        }
    }

    /**
     * 在 tool span 作用域内执行一次工具调用。
     *
     * <p>trace 启用时的 span 策略：</p>
     * <ul>
     *   <li><b>串行路径</b>（{@code parentCtx == null}）：current 栈正常，startSpan("tool")
     *       自动以本轮 llm span 为 parent。</li>
     *   <li><b>并行路径</b>（{@code parentCtx != null}）：worker 线程 ThreadLocal 空，
     *       用 startChild(parentCtx, "tool") 显式恢复 parent（边界2）。</li>
     * </ul>
     * trace 未启用时（tracer 为 null）直接执行，无任何 span 开销。
     */
    private ToolOutcome executeWithToolSpan(RunAuthorization auth, ToolCall tc, SpanContext parentCtx,
                                            Message assistantMessage, List<Message> parentMessages, String traceId,
                                            String runId, BackgroundSubAgentManager bgManager,
                                            java.util.function.Consumer<AgentEvent> eventConsumer) {
        if (tracer == null || bgManager.modelContext().privateContext()) {
            return safeExecute(auth, tc, assistantMessage, parentMessages, traceId, runId, bgManager, eventConsumer);
        }
        Tracer.ScopedSpan toolSpan = parentCtx != null
                ? tracer.startChild(parentCtx, SpanAttributes.SpanType.TOOL, tc.name())
                : tracer.startSpan(SpanAttributes.SpanType.TOOL, tc.name());
        // 注意：safeExecute 对工具/子代理执行错误采用软失败（捕获后回灌 LLM，不抛出），
        // 错误状态由 RecordingCallback.onToolError 标记到 span；这里只兜底真正向上传播的异常
        // （如拦截器抛出的 AgentException）。
        try {
            ToolOutcome outcome = safeExecute(auth, tc, assistantMessage, parentMessages, traceId, runId, bgManager, eventConsumer);
            if (outcome.denied) {
                toolSpan.markErrorMessage(ToolAuthorizationException.safeHint(denialCodeFrom(outcome.result)));
            }
            return outcome;
        } catch (RuntimeException e) {
            toolSpan.markError(e);
            throw e;
        } finally {
            toolSpan.close();
        }
    }

    /**
     * 安全执行工具调用：授权门禁 → callback → before 拦截 → 执行 → after 拦截。
     *
     * <p>授权拒绝与内部 scoped registry 拒绝跳过 before/after、不重试、零外部调用，
     * 并按固定公开码返回结构化失败。</p>
     */
    private ToolOutcome safeExecute(RunAuthorization auth, ToolCall tc, Message assistantMessage,
                                    List<Message> parentMessages, String traceId, String runId,
                                    BackgroundSubAgentManager bgManager,
                                    java.util.function.Consumer<AgentEvent> eventConsumer) {
        RunModelContext model = bgManager.modelContext();
        model.checkActive();
        boolean observeContent = !model.privateContext();
        if (isNestedDelegationTool(tc.name())) {
            return ToolOutcome.denied(recordDenial(tc, ToolAuthorizationException.CODE_NOT_AVAILABLE,
                    traceId, eventConsumer, false, false, observeContent));
        }
        AgentRunContext runContext = auth != null ? auth.context() : null;
        ToolCallContext ctx = runContext != null
                ? new ToolCallContext(tc.id(), tc.name(), tc.arguments(), assistantMessage, runContext)
                : new ToolCallContext(tc.id(), tc.name(), tc.arguments(), assistantMessage);

        // 0. 靠近实际调用的授权门禁（发现交集 + 当前策略；Pure/幂等）
        if (auth != null) {
            String code = auth.checkExecution(tc.name(), currentTargetName(tc, bgManager),
                    currentTargetId(tc, bgManager), tc.id(), tc.arguments(), bgManager);
            if (code != null) {
                return ToolOutcome.denied(recordDenial(tc, code, traceId, eventConsumer, false, false, observeContent));
            }
        }

        // 1. callback: onToolStart（唯一触发点；AgentEvent.ToolStart 由 doRunWithLoop 在原位发出）
        if (observeContent) {
            callback.onToolStart(new ToolStartEvent(traceId, tc));
        }

        // 1b. callback 可能触发动态撤销：在 before 拦截器之前再检查一次，保证拒绝零拦截器副作用
        if (auth != null) {
            String code = auth.checkExecution(tc.name(), currentTargetName(tc, bgManager),
                    currentTargetId(tc, bgManager), tc.id(), tc.arguments(), bgManager);
            if (code != null) {
                return ToolOutcome.denied(recordDenial(tc, code, traceId, eventConsumer, false, false, observeContent));
            }
        }
        long start = System.currentTimeMillis();

        try {
            // 2. before 拦截器链（任一 block 即短路）
            for (BeforeToolCall before : beforeInterceptors) {
                model.checkActive();
                BeforeResult br = before.before(ctx);
                if (br.blocked()) {
                    long latencyMs = System.currentTimeMillis() - start;
                    // block 视为错误：触发 onToolError（reason 文本），无 onToolComplete
                    if (observeContent) {
                        callback.onToolError(new ToolErrorEvent(traceId, tc.id(), tc.name(), tc.arguments(),
                                new RuntimeException(br.reason()), latencyMs));
                    }
                    return ToolOutcome.ok(br.reason());
                }
            }

            // 2b. before 拦截器后、真实 dispatch 动作前再次校验（before 回调可能触发动态撤销）
            if (auth != null) {
                String code = auth.checkExecution(tc.name(), currentTargetName(tc, bgManager),
                        currentTargetId(tc, bgManager), tc.id(), tc.arguments(), bgManager);
                if (code != null) {
                    return ToolOutcome.denied(recordDenial(tc, code, traceId, eventConsumer, false, false, observeContent));
                }
            }

            // 3. 实际执行（按工具类型五路分流,瑕疵B）
            model.checkActive();
            String result;
            boolean isError = false;
            boolean fixedFailure = false;
            try {
                result = dispatchExecute(auth, tc, assistantMessage, parentMessages, runId, bgManager, eventConsumer);
            } catch (ToolAuthorizationException denial) {
                // 内部 scoped 入口拒绝：结构化失败，跳过 after、不重试、不被洗白
                return ToolOutcome.denied(recordDenial(tc, denial.publicCode(), traceId, eventConsumer, false, false, observeContent));
            } catch (AgentContextException failure) {
                model.checkActive();
                result = failure.subAgentMessage();
                isError = true;
                fixedFailure = true;
            } catch (Exception execEx) {
                // Tool errors remain soft failures so that the model can continue.
                result = observeContent ? "工具执行失败: " + execEx.getMessage() : "[TOOL_FAILED] TOOL_EXECUTION_FAILED";
                isError = true;
            }

            // scoped：仅在授权通过且实际执行后才发 AgentEvent.ToolStart，避免拒绝路径出现虚假 ToolStart；
            // legacy 路径的 ToolStart 仍在 doRunWithLoop 原位发出。
            if (auth != null && eventConsumer != null) {
                eventConsumer.accept(new AgentEvent.ToolStart(tc.name(), tc.arguments()));
            }

            // 4. after 拦截器链（链式：前一个输出作后一个输入）
            if (!fixedFailure) {
                for (AfterToolCall after : afterInterceptors) {
                    AfterResult ar = after.after(runContext != null
                            ? new ToolCallContext(tc.id(), tc.name(), tc.arguments(),
                                    assistantMessage, result, isError, runContext)
                            : new ToolCallContext(tc.id(), tc.name(), tc.arguments(),
                                    assistantMessage, result, isError));
                    if (ar.modified()) {
                        if (ar.content() != null) {
                            result = ar.content();
                        }
                        if (ar.isError() != null) {
                            isError = ar.isError();
                        }
                    }
                }
            }

            // 5. callback: onToolComplete 或 onToolError（唯一触发点）
            long latencyMs = System.currentTimeMillis() - start;
            if (observeContent) {
                if (isError) {
                    callback.onToolError(new ToolErrorEvent(traceId, tc.id(), tc.name(), tc.arguments(),
                            new RuntimeException(result), latencyMs));
                } else {
                    callback.onToolComplete(new ToolCompleteEvent(traceId, tc.id(), tc.name(), result, latencyMs));
                }
            }
            return ToolOutcome.ok(result);

        } catch (AgentException ae) {
            // 拦截器异常：上抛（不静默吞）。callback.onToolError 已在包装前的内层保证触发。
            throw ae;
        } catch (Exception e) {
            if (!observeContent) {
                throw new AgentContextException(AgentContextException.Code.RUN_FAILED);
            }
            // 拦截器异常包装为 AgentException
            long latencyMs = System.currentTimeMillis() - start;
            callback.onToolError(new ToolErrorEvent(traceId, tc.id(), tc.name(), tc.arguments(), e, latencyMs));
            throw new AgentException("工具拦截器执行失败: " + tc.name(), e);
        }
    }

    /**
     * 产出固定公开码与固定安全提示的结构化拒绝：不发 ToolStart/ToolEnd/SkillActivated，
     * 不向模型/事件/Trace 泄露私有诊断、异常原因、身份或句柄。
     */
    private String recordDenial(ToolCall tc, String code, String traceId,
                                java.util.function.Consumer<AgentEvent> eventConsumer,
                                boolean isSkill, boolean createOwnSpan, boolean observeContent) {
        String safeHint = ToolAuthorizationException.safeHint(code);
        if (eventConsumer != null) {
            eventConsumer.accept(new AgentEvent.ToolDenied(tc.id(), tc.name(), code, safeHint));
        }
        Tracer.ScopedSpan span = observeContent && createOwnSpan && tracer != null
                ? tracer.startSpan(SpanAttributes.SpanType.TOOL, isSkill ? "skill:" + tc.name() : tc.name())
                : null;
        try {
            if (observeContent && !isSkill) {
                callback.onToolError(new ToolErrorEvent(traceId, tc.id(), tc.name(), tc.arguments(),
                        ToolAuthorizationException.denied(code), 0L));
            }
        } finally {
            if (span != null) {
                span.markErrorMessage(safeHint);
                span.close();
            }
        }
        return ToolAuthorizationException.formatDenial(code);
    }

    /**
     * Skill 注入执行:取出 skill content → 触发 SkillActivated 事件 → 产出 tool result 确认 +
     * 按配置注入消息。skill 走独立路径,不经过 executeWithToolSpan/safeExecute(不碰 interceptor /
     * Tool callback —— D9 锁定 skill 用自己的 SkillActivated 事件)。
     * 授权门禁在 content 读取与消息注入之前执行。
     */
    private DispatchResult executeSkill(RunAuthorization auth, ToolCall tc, String traceId,
                                        Consumer<AgentEvent> eventConsumer, RunModelContext model) {
        boolean observeContent = !model.privateContext();
        if (auth != null) {
            String code = auth.checkExecution(tc.name(), null, null, tc.id(), tc.arguments(), null);
            if (code != null) {
                return DispatchResult.denied(recordDenial(tc, code, traceId, eventConsumer, true, true, observeContent));
            }
        }
        model.checkActive();
        SkillDefinition def = skillRegistry.get(tc.name());
        String content = def.content();

        // D9: skill 激活事件(独立于 Tool callback)
        if (eventConsumer != null) {
            eventConsumer.accept(new AgentEvent.SkillActivated(def.name(), content.length()));
        }

        // D9: trace span(skill 激活节点;复用 TOOL 类型 + span name 区分,design §5.3)
        Tracer.ScopedSpan skillSpan = observeContent && tracer != null
                ? tracer.startSpan(SpanAttributes.SpanType.TOOL, "skill:" + def.name()) : null;
        try {
            // 双消息注入:tool result(满足 tool-calling 协议)+ 按配置注入的知识。
            String toolResultText = "(skill " + def.name() + " 已加载,详见 Skill 注入内容)";
            Message injection = skillInjectionMode == SkillInjectionMode.USER
                    ? Message.user("[Skill: " + def.name() + "]\n" + content)
                    : Message.system(content);
            return DispatchResult.of(toolResultText, java.util.Collections.singletonList(injection));
        } finally {
            if (skillSpan != null) {
                skillSpan.close();
            }
        }
    }

    /** 解析当前工具调用的具体子代理目标名（仅代理类工具非空）。 */
    private String currentTargetName(ToolCall tc, BackgroundSubAgentManager bgManager) {
        if (toolRegistry.hasSubAgent(tc.name())) {
            return tc.name();
        }
        if (ToolRegistry.DELEGATE_TOOL_NAME.equals(tc.name())) {
            try {
                String name = parseAgentNameArg(tc.arguments());
                return toolRegistry.hasSubAgent(name) ? name : null;
            } catch (Exception e) {
                return null;
            }
        }
        if (ToolRegistry.GET_RESULT_TOOL_NAME.equals(tc.name())
                || ToolRegistry.STEER_TOOL_NAME.equals(tc.name())) {
            if (bgManager == null) return null;
            try {
                String id = parseStringArg(tc.arguments(), "subagent_id", tc.name());
                SubAgentRecord record = bgManager.findRecord(id);
                return record != null ? record.name() : null;
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    /** 解析本次 run 内的后台记录 ID（仅控制工具非空）。 */
    private String currentTargetId(ToolCall tc, BackgroundSubAgentManager bgManager) {
        if (ToolRegistry.GET_RESULT_TOOL_NAME.equals(tc.name())
                || ToolRegistry.STEER_TOOL_NAME.equals(tc.name())) {
            try {
                return parseStringArg(tc.arguments(), "subagent_id", tc.name());
            } catch (Exception e) {
                return null;
            }
        }
        return null;
    }

    /**
     * 执行阶段预检：按发现交集 + 具体目标 + run 归属计算拒绝码；返回 null 表示放行。
     */
    private String preCheckExecution(RunAuthorization auth, ToolCall tc, BackgroundSubAgentManager bgManager) {
        if (auth == null) {
            return null;
        }
        String toolName = tc.name();
        if (skillRegistry != null && skillRegistry.contains(toolName)) {
            return auth.checkExecution(toolName, null, null, tc.id(), tc.arguments(), bgManager);
        }
        if (toolRegistry.hasSubAgent(toolName)) {
            return auth.checkExecution(toolName, toolName, null, tc.id(), tc.arguments(), bgManager);
        }
        if (ToolRegistry.DELEGATE_TOOL_NAME.equals(toolName)) {
            String agentName;
            try {
                agentName = parseAgentNameArg(tc.arguments());
            } catch (Exception e) {
                return ToolAuthorizationException.CODE_TARGET_NOT_FOUND;
            }
            if (!toolRegistry.hasSubAgent(agentName)) {
                return ToolAuthorizationException.CODE_TARGET_NOT_FOUND;
            }
            if (!auth.allowedTargets().contains(agentName)) {
                return ToolAuthorizationException.CODE_TARGET_NOT_ALLOWED;
            }
            return auth.checkExecution(toolName, agentName, null, tc.id(), tc.arguments(), bgManager);
        }
        if (ToolRegistry.GET_RESULT_TOOL_NAME.equals(toolName)
                || ToolRegistry.STEER_TOOL_NAME.equals(toolName)) {
            String id;
            try {
                id = parseStringArg(tc.arguments(), "subagent_id", toolName);
            } catch (Exception e) {
                return ToolAuthorizationException.CODE_TARGET_NOT_FOUND;
            }
            SubAgentRecord record = bgManager.findRecord(id);
            if (record == null) {
                return ToolAuthorizationException.CODE_TARGET_NOT_FOUND;
            }
            return auth.checkExecution(toolName, record.name(), record.id(), tc.id(), tc.arguments(), bgManager);
        }
        return auth.checkExecution(toolName, null, null, tc.id(), tc.arguments(), bgManager);
    }

    private static String denialCodeFrom(String text) {
        String prefix = "[TOOL_DENIED] ";
        if (text == null || !text.startsWith(prefix)) {
            return ToolAuthorizationException.CODE_DENIED;
        }
        int idx = text.indexOf(": ", prefix.length());
        return idx > prefix.length() ? text.substring(prefix.length(), idx) : ToolAuthorizationException.CODE_DENIED;
    }

    /**
     * 按工具类型分流执行(五路分流,瑕疵B):
     * <ol>
     *   <li>独立子代理 tool:解析 run_in_background → 前台同步 / 后台 spawn</li>
     *   <li>delegate tool:解析 agentName + run_in_background → 同上</li>
     *   <li>get_subagent_result tool → bgManager.getResult(D3)</li>
     *   <li>steer_subagent tool → bgManager.steer(D6)</li>
     *   <li>普通工具 → ToolRegistry.execute(0.9.0 不变 / scoped 入口)</li>
     * </ol>
     */
    private String dispatchExecute(RunAuthorization auth, ToolCall tc, Message assistantMessage, List<Message> parentMessages,
                                   String runId, BackgroundSubAgentManager bgManager,
                                   java.util.function.Consumer<AgentEvent> eventConsumer) {
        AgentRunContext runContext = auth != null ? auth.context() : null;
        RunModelContext model = bgManager.modelContext();
        if (subAgent) {
            return executeToolInSubAgent(tc, runContext, model);
        }
        // 1. 独立子代理 tool：tool 名即子代理名
        if (toolRegistry.hasSubAgent(tc.name())) {
            SubAgentDefinition def = toolRegistry.getSubAgent(tc.name());
            String task = parseTaskArg(tc.arguments(), def.name());
            boolean background = parseBackgroundArg(tc.arguments());
            if (background) {
                return spawnOrThrow(auth, bgManager, tc.id(), def, task, assistantMessage,
                        parentMessages, runId, tc.name(), tc.arguments(), runContext);
            }
            return executeSubAgentTool(runContext, tc.id(), def, task, assistantMessage, parentMessages,
                    runId, eventConsumer, bgManager.modelContext(), bgManager.parentStreaming());
        }
        // 2. 通用 delegate tool：先解析 agentName 再定位子代理
        if (ToolRegistry.DELEGATE_TOOL_NAME.equals(tc.name())) {
            String agentName = parseAgentNameArg(tc.arguments());
            SubAgentDefinition def = toolRegistry.getSubAgent(agentName);
            String task = parseTaskArg(tc.arguments(), agentName);
            boolean background = parseBackgroundArg(tc.arguments());
            if (background) {
                return spawnOrThrow(auth, bgManager, tc.id(), def, task, assistantMessage,
                        parentMessages, runId, tc.name(), tc.arguments(), runContext);
            }
            return executeSubAgentTool(runContext, tc.id(), def, task, assistantMessage, parentMessages,
                    runId, eventConsumer, bgManager.modelContext(), bgManager.parentStreaming());
        }
        // 3. get_subagent_result tool(D3)
        if (ToolRegistry.GET_RESULT_TOOL_NAME.equals(tc.name())) {
            String subAgentId = parseStringArg(tc.arguments(), "subagent_id", "get_subagent_result");
            boolean wait = parseBooleanArg(tc.arguments(), "wait", false);
            if (auth != null) {
                return nonDeniedOrThrow(bgManager.getResultScoped(subAgentId, wait, auth, tc.arguments(), tc.id()));
            }
            return bgManager.getResultForTool(subAgentId, wait);
        }
        // 4. steer_subagent tool(D6)
        if (ToolRegistry.STEER_TOOL_NAME.equals(tc.name())) {
            String subAgentId = parseStringArg(tc.arguments(), "subagent_id", "steer_subagent");
            String message = parseStringArg(tc.arguments(), "message", "steer_subagent");
            if (auth != null) {
                return nonDeniedOrThrow(bgManager.steerScoped(subAgentId, message, auth, tc.arguments(), tc.id()));
            }
            return bgManager.steer(subAgentId, message);
        }
        return executeRegisteredTool(tc, runContext, model);
    }

    private String executeToolInSubAgent(ToolCall call, AgentRunContext context, RunModelContext model) {
        if (isNestedDelegationTool(call.name())) {
            throw ToolAuthorizationException.denied(ToolAuthorizationException.CODE_NOT_AVAILABLE);
        }
        try {
            // A child can only use the registry's ordinary handler path, even if a target is published now.
            return executeRegisteredTool(call, context, model);
        } catch (IllegalArgumentException | IllegalStateException failure) {
            if (isNestedDelegationTool(call.name())) {
                throw ToolAuthorizationException.denied(ToolAuthorizationException.CODE_NOT_AVAILABLE);
            }
            throw failure;
        }
    }

    private String executeRegisteredTool(ToolCall call, AgentRunContext context, RunModelContext model) {
        if (model.cancellable()) {
            return toolRegistry.executeGuarded(call.name(), call.arguments(), context, model::checkActive);
        }
        return context != null
                ? toolRegistry.execute(call.name(), call.arguments(), context)
                : toolRegistry.execute(call.name(), call.arguments());
    }

    private boolean isNestedDelegationTool(String name) {
        return subAgent && (toolRegistry.hasSubAgent(name) || ToolRegistry.DELEGATE_TOOL_NAME.equals(name)
                || ToolRegistry.GET_RESULT_TOOL_NAME.equals(name) || ToolRegistry.STEER_TOOL_NAME.equals(name));
    }

    private String nonDeniedOrThrow(String output) {
        if (output != null && output.startsWith("[TOOL_DENIED] ")) {
            throw ToolAuthorizationException.denied(denialCodeFrom(output));
        }
        return output;
    }

    private String spawnOrThrow(RunAuthorization auth, BackgroundSubAgentManager bgManager,
                                String parentToolCallId, SubAgentDefinition def, String task,
                                Message assistantMessage, List<Message> parentMessages, String runId,
                                String exposedToolName, String spawnArguments, AgentRunContext runContext) {
        String output = bgManager.spawnScoped(parentToolCallId, def, task, assistantMessage,
                parentMessages, runId, auth, exposedToolName, spawnArguments, runContext);
        if (output != null && output.startsWith("[TOOL_DENIED] ")) {
            throw ToolAuthorizationException.denied(denialCodeFrom(output));
        }
        return output;
    }

    /**
     * 执行前台子代理：构造裁剪上下文(或 resume)→ 动态构建子代理 Agent → 运行 → 返回最终文本。
     *
     * <p>D7 resume:配置了 chatMemoryStore 且有历史 → 走 resume(不注入父上下文);
     * 否则首次委派注入父上下文切片。</p>
     * <p>D12 后台/前台 context 截断:前台全量,后台截断(此处 background=false 用全量)。</p>
     * <p>D6 steer:前台不启用 enableSteer(无触发源)。</p>
     *
     * @param parentToolCallId 触发本次委派的父 tool-call id
     * @param eventConsumer    父级 AgentEvent 消费者，可为空
     */
    private String executeSubAgentTool(AgentRunContext runContext, String parentToolCallId,
                                       SubAgentDefinition def, String task,
                                       Message assistantMessage, List<Message> parentMessages,
                                       String runId, Consumer<AgentEvent> eventConsumer,
                                       RunModelContext parentModel, boolean streaming) {
        String subAgentId = UUID.randomUUID().toString();
        SubAgentResult sr = runSubAgentInternal(runContext, def, task, assistantMessage, parentMessages,
                runId, false, null, subAgentId, parentToolCallId, eventConsumer,
                parentModel.forSubAgent(def), streaming);
        return sr.displayText();
    }

    /**
     * 后台子代理执行入口(供 BackgroundSubAgentManager 调用,D6 启用 steer)。
     *
     * @param record 后台子代理记录(含 steer 队列 + recordId)
     * @param eventConsumer 父级事件安全出口
     */
    SubAgentResult executeBackgroundSubAgent(SubAgentRecord record, SubAgentDefinition def, String task,
                                             Message assistantMessage, List<Message> parentMessages,
                                             String runId,
                                             java.util.function.Consumer<AgentEvent> eventConsumer) {
        return executeBackgroundSubAgentScoped(null, record, def, task, assistantMessage,
                parentMessages, runId, eventConsumer, RunModelContext.LEGACY);
    }

    SubAgentResult executeBackgroundSubAgentScoped(AgentRunContext runContext, SubAgentRecord record,
                                                   SubAgentDefinition def, String task,
                                                   Message assistantMessage, List<Message> parentMessages,
                                                   String runId,
                                                   Consumer<AgentEvent> eventConsumer, RunModelContext model) {
        return runSubAgentInternal(runContext, def, task, assistantMessage, parentMessages, runId, true, record,
                record.id(), record.parentToolCallId(), eventConsumer, model, eventConsumer != null);
    }

    /**
     * 将子代理内部事件包装后投递给父级。观察者异常不可改变子代理业务执行结果。
     */
    private static void emitSubAgentProgress(java.util.function.Consumer<AgentEvent> eventConsumer,
                                             String subAgentId, String name, String task,
                                             String parentToolCallId, boolean background,
                                             AgentEvent childEvent) {
        try {
            eventConsumer.accept(new AgentEvent.SubAgentProgress(
                    subAgentId, name, task, parentToolCallId, background, childEvent));
        } catch (Exception ignored) {
            // 事件观察失败不影响子代理执行。
        }
    }

    /**
     * 子代理执行核心(D5 隔离 + D6 steer + D7 resume + D9 graceful + D12 截断 + 瑕疵C conversationId)。
     */
    private SubAgentResult runSubAgentInternal(AgentRunContext runContext, SubAgentDefinition def, String task,
                                               Message assistantMessage, List<Message> parentMessages,
                                               String runId, boolean background, SubAgentRecord record,
                                               String subAgentId, String parentToolCallId,
                                               Consumer<AgentEvent> eventConsumer, RunModelContext model,
                                               boolean streaming) {
        // 父 AND 子策略：身份与资源不变，子代理不可提权
        AgentRunContext childContext = runContext == null ? null
                : runContext.narrow(def.authorizationPolicy() != null
                        ? def.authorizationPolicy() : ToolAuthorizationPolicy.allowAll());
        // D7 resume + 瑕疵C conversationId
        com.non.chain.memory.ChatMemoryStore store = def.chatMemoryStore();
        String conversationId = background
                ? runId + ":" + def.name() + ":" + (record != null ? record.id() : "noid")
                : runId + ":" + def.name();
        boolean isResume = false;
        List<Message> history = null;
        if (store != null) {
            try {
                history = store.getMessages(conversationId);
                isResume = history != null && !history.isEmpty();
            } catch (Exception ignored) {
                isResume = false;
            }
        }

        // 1. 组装子代理消息
        List<Message> childMessages = new ArrayList<>();
        childMessages.add(Message.system(def.systemPrompt()));
        if (isResume) {
            // resume:不注入父上下文(D12),用自己的历史
            childMessages.addAll(history);
        } else {
            // 首次委派:注入父上下文切片
            ContextSelector selector = def.contextSelector() != null
                    ? def.contextSelector()
                    : (background ? BACKGROUND_CONTEXT_SELECTOR : DEFAULT_CONTEXT_SELECTOR);
            List<Message> parentSlice = selector.select(parentMessages, assistantMessage, task);
            childMessages.addAll(normalizeSubAgentContext(parentSlice));
        }
        childMessages.add(Message.user(task));

        // 2. 动态构造子代理
        LLM childLlm = def.llmOverride() != null ? def.llmOverride() : this.llm;
        ToolRegistry childRegistry = def.toolRegistry() != null ? def.toolRegistry() : new ToolRegistry();
        Agent.Builder childBuilder = Agent.builder(childLlm, childRegistry)
                .systemPrompt(def.systemPrompt())
                .graceTurns(DEFAULT_GRACE_TURNS)   // D9 子代理统一 graceful
                .skillInjectionMode(skillInjectionMode)
                .callback(ChainCallbackUtil.noop()); // 父/子【用户面】callback 隔离(既有承诺不变)
        if (background) {
            childBuilder.enableSteer();  // D6 后台子代理启用 steer
        }
        if (def.maxIterations() != null) {
            childBuilder.maxIterations(def.maxIterations());
        }
        for (BeforeToolCall b : def.beforeInterceptors()) {
            childBuilder.addBeforeToolCall(b);
        }
        for (AfterToolCall a : def.afterInterceptors()) {
            childBuilder.addAfterToolCall(a);
        }
        // D13 子代理 skill 预加载:把 def 的 skillRegistry 传给子代理
        if (def.skillRegistry() != null) {
            childBuilder.skillRegistry(def.skillRegistry());
        }
        // 边界1(SubAgent 全树下钻):录制层不隔离,注入父 tracer + current SpanContext
        if (!model.privateContext() && tracer != null) {
            SpanContext subParentCtx = Tracer.current();
            if (subParentCtx != null) {
                childBuilder.trace(tracer.store()).parentSpanContext(subParentCtx);
            }
        }
        childBuilder.subAgent = true;
        Agent child = childBuilder.build();

        // D6 后台模式:把 child 注册到 record(steer 桥接)+ drain 已累积的 steer
        if (background && record != null) {
            record.childAgent(child);
            // drain spawn 前已注入的 steer 到 child 内部队列
            String s;
            while ((s = record.pendingSteers().poll()) != null) {
                child.steer(s);
            }
            // 运行中后续的 steer 通过 bgManager.steer → child.steer 直接桥接(见 record.childAgent)
        }

        // 3. 运行子代理。父级订阅事件时，子 Agent 走既有 streaming overload，
        // 并将每个内部事件包装为带调用上下文的 SubAgentProgress。
        Consumer<AgentEvent> childEvents = !streaming ? null : model.privateContext() ? event -> {}
                : event -> emitSubAgentProgress(eventConsumer, subAgentId, def.name(), task,
                        parentToolCallId, background, event);
        ChatResult childResult = child.runInternal(model, childEvents, () -> {
            model.requireSupported(childLlm);
            return child.doRunWithLoop(childContext, new ArrayList<>(childMessages), childEvents, model);
        });
        String content = childResult.content() != null ? childResult.content() : "";

        // 4. D7 resume:存回历史(去掉 systemPrompt)
        if (store != null) {
            try {
                List<Message> toStore = new ArrayList<>();
                for (Message m : childMessages) {
                    if (!"system".equals(m.role())) {
                        toStore.add(m);
                    }
                }
                store.updateMessages(conversationId, toStore);
            } catch (Exception ignored) {
                // 存储失败不影响主流程
            }
        }

        // 5. 推断 status(瑕疵A:子代理内部 graceful 已处理,这里从结果推断)
        // 子代理 run 不抛异常(graceful),content 即最终文本。status 默认 COMPLETED。
        return new SubAgentResult(content, SubAgentStatus.COMPLETED);
    }

    /** 子代理/delegate 工具共享的 JSON 参数解析器（与 ToolRegistry.parseArguments 同语义）。 */
    private static final ObjectMapper SUBAGENT_ARG_MAPPER = new ObjectMapper();

    /** 从独立子代理 tool 的 arguments 中解析 {@code task}。 */
    private String parseTaskArg(String arguments, String agentName) {
        Map<String, Object> map = parseArgsMap(arguments, "子代理调用");
        Object task = map.get("task");
        if (task == null || task.toString().isBlank()) {
            throw new IllegalArgumentException("子代理调用缺少 task 参数: " + agentName);
        }
        return task.toString();
    }

    /** 从通用 delegate tool 的 arguments 中解析 {@code agentName}。 */
    private String parseAgentNameArg(String arguments) {
        Map<String, Object> map = parseArgsMap(arguments, "delegate 调用");
        Object name = map.get("agentName");
        if (name == null || name.toString().isBlank()) {
            throw new IllegalArgumentException("delegate 调用缺少 agentName 参数");
        }
        return name.toString();
    }

    /**
     * 把子代理/delegate tool 的 JSON arguments 解析为 Map（与 {@code ToolRegistry.parseArguments}
     * 同语义，错误文案带前缀 {@code prefix} 以区分调用来源）。
     */
    private Map<String, Object> parseArgsMap(String arguments, String prefix) {
        if (arguments == null || arguments.isBlank()) {
            throw new IllegalArgumentException(prefix + "参数为空");
        }
        try {
            Object parsed = SUBAGENT_ARG_MAPPER.readValue(arguments.trim(), Object.class);
            if (!(parsed instanceof Map)) {
                throw new IllegalArgumentException(prefix + "参数必须是 JSON 对象: " + arguments);
            }
            @SuppressWarnings("unchecked")
            Map<String, Object> map = (Map<String, Object>) parsed;
            return map;
        } catch (JsonProcessingException e) {
            throw new IllegalArgumentException(prefix + "参数 JSON 解析失败: " + arguments, e);
        }
    }

    /**
     * 按当前暴露模式解析并过滤传给 LLM 的工具列表，同时记录本轮发现允许快照。
     * 无上下文（legacy 内部兼容路径）时与改动前完全一致。
     */
    private List<Tool> resolveToolsForCurrentExposureMode(RunAuthorization auth) {
        List<Tool> tools = new ArrayList<>();
        tools.addAll(filterTools(toolRegistry.getRegularTools(), null, auth));

        Set<String> allowedTargets = new LinkedHashSet<>();
        Map<String, Set<String>> controlTargets = new java.util.LinkedHashMap<>();
        if (!subAgent) {
            addSubAgentTools(tools, auth, allowedTargets, controlTargets);
        }

        // skill:无参数 function 拼在末尾(skillRegistry==null 时跳过,零影响)
        if (skillRegistry != null) {
            tools.addAll(filterTools(skillRegistry.getSkillTools(), null, auth));
        }
        if (auth != null) {
            Set<String> allowedTools = new LinkedHashSet<>();
            for (Tool t : tools) {
                allowedTools.add(t.name());
            }
            auth.snapshot(allowedTools, allowedTargets, controlTargets);
        }
        return tools;
    }

    private void addSubAgentTools(List<Tool> tools, RunAuthorization auth, Set<String> allowedTargets,
                                   Map<String, Set<String>> controlTargets) {
        if (auth != null) {
            for (String name : toolRegistry.subAgentNames()) {
                String exposedTool = subAgentExposureMode == SubAgentExposureMode.DELEGATE
                        ? ToolRegistry.DELEGATE_TOOL_NAME : name;
                if (auth.allowsDiscovery(exposedTool, name)) {
                    allowedTargets.add(name);
                }
            }
        }

        if (subAgentExposureMode == SubAgentExposureMode.DELEGATE) {
            Optional<Tool> delegate = auth != null
                    ? toolRegistry.getDelegateSubAgentTool(new ArrayList<>(allowedTargets))
                    : toolRegistry.getDelegateSubAgentTool();
            // 有允许子代理即暴露 DELEGATE 工具，enum 已由 allowedTargets 限定；
            // 不再对容器工具额外要求 (toolName, targetName=null) 的发现授权。
            delegate.ifPresent(tools::add);
        } else {
            for (Tool t : toolRegistry.getDirectSubAgentTools()) {
                String target = t.name();
                if (auth == null || (allowedTargets.contains(target) && auth.allowsDiscovery(target, target))) {
                    tools.add(t);
                }
            }
        }
        // 控制工具按「控制工具名 + 具体子代理目标」分别发现授权；仅对存在允许目标的控制工具暴露
        List<Tool> control = auth != null
                ? toolRegistry.getSubAgentControlTools(new ArrayList<>(allowedTargets))
                : toolRegistry.getSubAgentControlTools();
        for (Tool t : control) {
            if (auth == null) {
                tools.add(t);
                continue;
            }
            Set<String> allowedForThisControl = new LinkedHashSet<>();
            for (String target : allowedTargets) {
                if (auth.allowsDiscovery(t.name(), target)) {
                    allowedForThisControl.add(target);
                }
            }
            controlTargets.put(t.name(), allowedForThisControl);
            if (!allowedForThisControl.isEmpty()) {
                tools.add(t);
            }
        }
    }

    private static List<Tool> filterTools(List<Tool> candidates, String targetName, RunAuthorization auth) {
        List<Tool> result = new ArrayList<>();
        for (Tool tool : candidates) {
            if (auth == null || auth.allowsDiscovery(tool.name(), targetName)) {
                result.add(tool);
            }
        }
        return result;
    }

    /** 框架默认上下文裁剪：排除 llmVisible=false（含 note），保留其余父消息。 */
    private static final ContextSelector DEFAULT_CONTEXT_SELECTOR = (parentMessages, assistantMessage, task) -> {
        List<Message> visible = new ArrayList<>(parentMessages.size());
        for (Message m : parentMessages) {
            if (m.llmVisible()) {
                visible.add(m);
            }
        }
        return visible;
    };

    /** D12 后台默认截断:只取最近 4 条可见消息(避免并行后台 token 爆炸) */
    private static final int BACKGROUND_CONTEXT_WINDOW = 4;
    private static final ContextSelector BACKGROUND_CONTEXT_SELECTOR = (parentMessages, assistantMessage, task) -> {
        List<Message> visible = new ArrayList<>();
        for (Message m : parentMessages) {
            if (m.llmVisible()) {
                visible.add(m);
            }
        }
        int n = Math.min(visible.size(), BACKGROUND_CONTEXT_WINDOW);
        return new ArrayList<>(visible.subList(visible.size() - n, visible.size()));
    };

    /**
     * 归一化进入 SubAgent 的父上下文：过滤不可见消息/父 system，并保证工具调用消息成组。
     *
     * <p>ContextSelector 可以自定义选择结果，但不能绕过这层协议安全边界。输入消息不被修改，
     * 返回列表只复用合法的原消息对象。</p>
     */
    private static List<Message> normalizeSubAgentContext(List<Message> selected) {
        if (selected == null || selected.isEmpty()) {
            return new ArrayList<>();
        }

        List<Message> visible = new ArrayList<>(selected.size());
        for (Message message : selected) {
            if (message != null && message.llmVisible() && !"system".equals(message.role())) {
                visible.add(message);
            }
        }

        List<Message> normalized = new ArrayList<>(visible.size());
        int index = 0;
        while (index < visible.size()) {
            Message message = visible.get(index);
            if ("tool".equals(message.role())) {
                // 没有先行 assistant(toolCalls) 的 tool 结果是孤立消息。
                index++;
                continue;
            }
            if (isAssistantWithToolCalls(message)) {
                int groupEnd = findCompleteToolGroupEnd(visible, index);
                if (groupEnd >= 0) {
                    for (int i = index; i <= groupEnd; i++) {
                        normalized.add(visible.get(i));
                    }
                    index = groupEnd + 1;
                } else {
                    // 丢弃 assistant 及其紧邻的 tool 片段；后续孤立 tool 会在下一轮扫描跳过。
                    index = skipToolFragment(visible, index);
                }
                continue;
            }
            normalized.add(message);
            index++;
        }
        return normalized;
    }

    private static int findCompleteToolGroupEnd(List<Message> messages, int assistantIndex) {
        Message assistant = messages.get(assistantIndex);
        List<ToolCall> toolCalls = assistant.toolCalls();
        Set<String> expected = new LinkedHashSet<>();
        for (ToolCall toolCall : toolCalls) {
            if (toolCall == null || toolCall.id() == null || toolCall.id().isBlank()
                    || !expected.add(toolCall.id())) {
                return -1;
            }
        }

        Set<String> seen = new HashSet<>();
        int index = assistantIndex + 1;
        while (index < messages.size() && "tool".equals(messages.get(index).role())) {
            if (seen.equals(expected)) {
                return index - 1;
            }
            String toolCallId = messages.get(index).toolCallId();
            if (toolCallId == null || !expected.contains(toolCallId) || !seen.add(toolCallId)) {
                return -1;
            }
            index++;
        }
        return seen.equals(expected) ? index - 1 : -1;
    }

    private static int skipToolFragment(List<Message> messages, int assistantIndex) {
        int index = assistantIndex + 1;
        while (index < messages.size() && "tool".equals(messages.get(index).role())) {
            index++;
        }
        return index;
    }

    private static boolean isAssistantWithToolCalls(Message message) {
        return "assistant".equals(message.role())
                && message.toolCalls() != null
                && !message.toolCalls().isEmpty();
    }

    /** D11 从 tool arguments 解析 run_in_background(默认 false) */
    private boolean parseBackgroundArg(String arguments) {
        try {
            Map<String, Object> map = parseArgsMap(arguments, "子代理调用");
            Object bg = map.get("run_in_background");
            return bg != null && Boolean.parseBoolean(bg.toString());
        } catch (Exception e) {
            return false;
        }
    }

    /** 解析 String 参数 */
    private String parseStringArg(String arguments, String key, String toolName) {
        Map<String, Object> map = parseArgsMap(arguments, toolName);
        Object val = map.get(key);
        if (val == null || val.toString().isBlank()) {
            throw new IllegalArgumentException(toolName + " 缺少 " + key + " 参数");
        }
        return val.toString();
    }

    /** 解析 boolean 参数(带默认值) */
    private boolean parseBooleanArg(String arguments, String key, boolean defaultValue) {
        try {
            Map<String, Object> map = parseArgsMap(arguments, key);
            Object val = map.get(key);
            return val != null ? Boolean.parseBoolean(val.toString()) : defaultValue;
        } catch (Exception e) {
            return defaultValue;
        }
    }

    public static class Builder {

        private final LLM llm;
        private final ToolRegistry toolRegistry;
        private String systemPrompt;
        private int maxIterations = DEFAULT_MAX_ITERATIONS;
        private int graceTurns = DEFAULT_GRACE_TURNS;   // D9:默认 3;0 = 禁用 graceful(回退0.9.0硬截断抛异常)
        private ChainCallback callback;
        private ChatMemory memory;
        private ContextProvider contextProvider;
        private TokenBudget tokenBudget;
        private Executor executor = ForkJoinPool.commonPool();
        private SubAgentExposureMode subAgentExposureMode = SubAgentExposureMode.DIRECT;
        private boolean subAgent;
        private final List<BeforeToolCall> beforeInterceptors = new ArrayList<>();
        private final List<AfterToolCall> afterInterceptors = new ArrayList<>();

        /** skill 注册中心;null = 无 skill。 */
        private SkillRegistry skillRegistry;
        /** skill 注入模式;默认 SYSTEM，保持既有消息序列。 */
        private SkillInjectionMode skillInjectionMode = SkillInjectionMode.SYSTEM;

        // ---- 后台子代理配置(D4)----
        private ExecutorService backgroundExecutor;       // 默认 null → run() 时按 maxBackgroundRunning 创建
        private int maxBackgroundRunning = 4;             // D4 运行上限
        private Integer spawnCeiling;                     // D4 熔断:null = 自适应(maxIterations × maxRunning × 2)
        private long awaitTimeoutMs = 60_000;             // D3 Complete 前等待超时

        // ---- steer(D6):null = 未启用(顶层/前台 Agent),子代理构造时 enableSteer ----
        private BlockingQueue<String> pendingSteers;

        // ---- trace（构建期决定，运行期生效） ----
        private TraceStore traceStore;
        /** Builder 复用的 tracer/recordingCallback（同一 Agent 实例共享一份）。 */
        private Tracer tracer;
        private RecordingCallback recordingCallback;
        /** SubAgent 注入的父 span context（边界1）。 */
        private SpanContext parentSpanContext;

        private Builder(LLM llm, ToolRegistry toolRegistry) {
            this.llm = llm;
            this.toolRegistry = toolRegistry;
        }

        public Builder systemPrompt(String systemPrompt) {
            this.systemPrompt = systemPrompt;
            return this;
        }

        /** Loads dynamic context only for top-level scoped runs. */
        public Builder contextProvider(ContextProvider provider) {
            this.contextProvider = Objects.requireNonNull(provider, "provider");
            return this;
        }

        /** Checks each request against the active model's context window. */
        public Builder tokenBudget(TokenBudget budget) {
            this.tokenBudget = Objects.requireNonNull(budget, "budget");
            return this;
        }

        public Builder maxIterations(int maxIterations) {
            this.maxIterations = maxIterations;
            return this;
        }

        /**
         * 设置回调，用于观察 agent 及内部 LLM/Tool 的执行过程
         *
         * <pre>{@code
         * .callback(new ChainCallback() {
         *     @Override
         *     public void onLlmComplete(LlmCompleteEvent event) {
         *         System.out.println("LLM 耗时: " + event.latencyMs() + "ms");
         *     }
         * })
         * }</pre>
         */
        public Builder callback(ChainCallback callback) {
            this.callback = callback;
            return this;
        }

        /**
         * 通过 ChainContext 注入回调
         */
        public Builder chainContext(ChainContext chainContext) {
            if (chainContext != null && this.callback == null) {
                this.callback = chainContext.callback();
            }
            return this;
        }

        /**
         * 启用执行链路遥测录制（opt-in）。
         *
         * <p>传入非空 {@link TraceStore} 即开启录制：Agent 每次执行会生成一棵 OTel 风格 span 树
         * （agent_run 根 + 内嵌 LLM/Tool/SubAgent 子 span），存入 store，调用方可凭
         * {@link ChatResult#runtimeId()} 拉回完整 trace。失败路径下 runtimeId 通过
         * {@code TraceRuntimeIds.find(throwable)} 从异常里提取。</p>
         *
         * <p><b>默认全关</b>：不调用本方法 = 不录制 = 零开销、零行为变化。
         * 不引入全局 static 开关、不加 ServiceLoader 自动发现。</p>
         *
         * <pre>{@code
         * InMemoryTraceStore store = new InMemoryTraceStore();
         * Agent agent = Agent.builder(llm, registry)
         *     .systemPrompt("...")
         *     .trace(store)        // ← 启用录制
         *     .build();
         * ChatResult r = agent.run("你好");
         * Trace trace = store.getTrace(r.runtimeId()).orElseThrow();
         * }</pre>
         */
        public Builder trace(TraceStore traceStore) {
            this.traceStore = traceStore;
            return this;
        }

        /**
         * 设置对话记忆，用于自动管理多轮对话历史。
         *
         * <p>配置后，{@code run(String)} 会自动将消息存入 Memory，
         * 并在下次调用时携带历史上下文。{@code run(List<Message>)} 不受影响。</p>
         *
         * <pre>{@code
         * ChatMemory memory = MessageWindowChatMemory.builder()
         *     .maxMessages(20)
         *     .conversationId("user-1")
         *     .build();
         *
         * Agent agent = Agent.builder(llm, toolRegistry)
         *     .memory(memory)
         *     .build();
         *
         * agent.run("我叫小明");
         * agent.run("我叫什么名字？"); // 能记住 "小明"
         * }</pre>
         */
        public Builder memory(ChatMemory memory) {
            this.memory = memory;
            return this;
        }

        /**
         * 设置用于并行执行多个工具调用的线程池。
         *
         * <p>默认使用 {@link ForkJoinPool#commonPool()}。设置为 {@code null} 时
         * 多个工具调用将串行执行。</p>
         *
         * <pre>{@code
         * Agent agent = Agent.builder(llm, toolRegistry)
         *     .executor(Executors.newFixedThreadPool(4))
         *     .build();
         * }</pre>
         */
        public Builder executor(Executor executor) {
            this.executor = executor;
            return this;
        }

        /**
         * 设置子代理暴露模式（构建期固定，运行时不可切换）。
         *
         * <ul>
         *   <li>{@link SubAgentExposureMode#DIRECT}（默认）：每个子代理暴露为独立 tool。</li>
         *   <li>{@link SubAgentExposureMode#DELEGATE}：只暴露单个 {@code delegate_to_subagent} tool。</li>
         * </ul>
         * 传 {@code null} 回退默认值 {@code DIRECT}。
         */
        public Builder subAgentExposureMode(SubAgentExposureMode mode) {
            this.subAgentExposureMode = mode == null ? SubAgentExposureMode.DIRECT : mode;
            return this;
        }

        /**
         * 注册 skill 中心。skill 是过程性知识/指令文本,LLM 通过 tool-calling 点选后按
         * {@link #skillInjectionMode(SkillInjectionMode)} 注入消息。不调用则该 Agent 无 skill 能力,
         * 行为与 0.10.0 一致。
         *
         * <p>命名冲突在 {@link #build()} 时校验:skill 名不能与 tool 名 / sub-agent 名 /
         * 框架保留名(delegate_to_subagent 等)重复,否则 fail-fast。</p>
         */
        public Builder skillRegistry(SkillRegistry skillRegistry) {
            this.skillRegistry = skillRegistry;
            return this;
        }

        /**
         * 设置 Skill 被点选后的知识注入角色。
         *
         * <p>默认 {@link SkillInjectionMode#SYSTEM}，保持既有行为。对于不支持在对话中
         * 追加多条 system 消息的模型 Chat Template，可显式设为
         * {@link SkillInjectionMode#USER}；此时内容会带 {@code [Skill: name]} 边界。
         * 传 {@code null} 回退默认值 {@code SYSTEM}。</p>
         */
        public Builder skillInjectionMode(SkillInjectionMode skillInjectionMode) {
            this.skillInjectionMode = skillInjectionMode == null
                    ? SkillInjectionMode.SYSTEM : skillInjectionMode;
            return this;
        }

        /**
         * 设置 graceful max turns 的 grace 阶段轮数(D9)。
         *
         * <ul>
         *   <li>默认 3:超 maxIterations 后注入"收尾"消息,给最多 graceTurns 轮收尾</li>
         *   <li>0:禁用 graceful,回退 0.9.0 硬截断(超 maxIterations 抛 AgentException)</li>
         * </ul>
         * <p><b>破坏性变更(§9.2)</b>:本次顶层和子代理统一走 graceful。设为 0 可恢复 0.9.0 抛异常语义。</p>
         */
        public Builder graceTurns(int graceTurns) {
            this.graceTurns = Math.max(0, graceTurns);
            return this;
        }

        /**
         * 后台子代理线程池(D4)。默认 null → run() 时按 {@link #maxBackgroundRunning} 创建固定池。
         */
        public Builder backgroundExecutor(ExecutorService exec) {
            this.backgroundExecutor = exec;
            return this;
        }

        /**
         * 后台子代理运行上限(D4),默认 4。超出的 spawn 进 FIFO 队列。
         */
        public Builder maxBackgroundRunning(int n) {
            this.maxBackgroundRunning = Math.max(1, n);
            return this;
        }

        /**
         * 后台子代理总派发熔断(D4)。默认 null = 自适应(maxIterations × maxRunning × 2)。
         */
        public Builder spawnCeiling(int ceiling) {
            this.spawnCeiling = Math.max(1, ceiling);
            return this;
        }

        /**
         * Complete 前等待后台完成的全局超时(D3),默认 60 秒。
         */
        public Builder awaitTimeoutMs(long ms) {
            this.awaitTimeoutMs = Math.max(1000, ms);
            return this;
        }

        /**
         * 启用 steer 队列(D6)。仅子代理构造时框架内部调用,顶层/前台 Agent 不启用。
         */
        Builder enableSteer() {
            this.pendingSteers = new java.util.concurrent.LinkedBlockingQueue<>();
            return this;
        }

        /**
         * 添加 before 工具拦截器，在工具实际执行前调用，可阻止执行。
         * 多个拦截器按添加顺序串行调用，任一返回 block 即短路。
         *
         * <pre>{@code
         * .addBeforeToolCall(ctx -> {
         *     if (ctx.arguments().contains("rm -rf")) {
         *         return BeforeResult.block("危险命令禁止");
         *     }
         *     return BeforeResult.pass();
         * })
         * }</pre>
         */
        public Builder addBeforeToolCall(BeforeToolCall interceptor) {
            if (interceptor != null) {
                this.beforeInterceptors.add(interceptor);
            }
            return this;
        }

        /**
         * 添加 after 工具拦截器，在工具执行完成后、结果回灌 LLM 前调用，可改写结果。
         * 多个拦截器按添加顺序链式调用（前一个输出作后一个输入）。
         *
         * <pre>{@code
         * .addAfterToolCall(ctx -> AfterResult.content(maskSecrets(ctx.result())))
         * }</pre>
         */
        public Builder addAfterToolCall(AfterToolCall interceptor) {
            if (interceptor != null) {
                this.afterInterceptors.add(interceptor);
            }
            return this;
        }

        public Agent build() {
            if (callback == null) {
                callback = ChainCallbackUtil.noop();
            }
            // D12: skill 命名冲突校验(skill 名不能与 tool / sub-agent / 框架保留名重复)
            if (skillRegistry != null) {
                validateSkillNaming(skillRegistry, toolRegistry);
            }
            // 启用 trace 录制：构造 Tracer + RecordingCallback，并把录制 callback 与用户 callback 组合。
            // 用户面 callback 与录制 callback 是两个独立实例（design §4.2 边界1）：
            // SubAgent 用户隔离靠传 noop()（只隔离用户 callback），recordingCallback 单独注入下钻。
            if (traceStore != null) {
                this.tracer = new Tracer(traceStore);
                this.recordingCallback = new RecordingCallback();
                // CompositeCallback 独立执行每个 callback 且异常隔离（safeInvoke 静默吞）；
                // RecordingCallback 内部也做了静默隔离，录制失败不污染主流程。
                // 注意：RecordingCallback 只填充载荷，span 由 Agent/Graph 显式建/关。
                this.callback = CompositeCallback.of(callback, recordingCallback);
            }
            return new Agent(this);
        }

        /**
         * D12: skill 命名冲突校验。skill 名不能与已注册的 tool 名 / sub-agent 名 /
         * 框架保留名(delegate_to_subagent / get_subagent_result / steer_subagent)重复,
         * 否则 fail-fast 抛 IllegalStateException。
         */
        private static void validateSkillNaming(SkillRegistry sr, ToolRegistry tr) {
            java.util.Set<String> reserved = new java.util.HashSet<>();
            for (Tool t : tr.getRegularTools()) {
                reserved.add(t.name());
            }
            reserved.addAll(tr.subAgentNames());
            reserved.add(ToolRegistry.DELEGATE_TOOL_NAME);
            reserved.add(ToolRegistry.GET_RESULT_TOOL_NAME);
            reserved.add(ToolRegistry.STEER_TOOL_NAME);

            for (String skillName : sr.skillNames()) {
                if (reserved.contains(skillName)) {
                    throw new IllegalStateException(
                            "skill 名 '" + skillName + "' 与已注册的工具/子代理/保留名冲突");
                }
            }
        }

        /**
         * 注入父 span context（SubAgent 全树下钻用，边界1）。包级入口，框架内部使用。
         */
        Builder parentSpanContext(SpanContext parentSpanContext) {
            this.parentSpanContext = parentSpanContext;
            return this;
        }

        /** 复用已构造的 tracer（SubAgent 注入用）。包级入口，框架内部使用。 */
        Tracer tracer() {
            return tracer;
        }

        /** 复用已构造的 recordingCallback（SubAgent 注入用）。包级入口，框架内部使用。 */
        RecordingCallback recordingCallback() {
            return recordingCallback;
        }
    }

    /** 工具执行结果及授权拒绝标记（拒绝时不发 ToolEnd/SkillActivated）。 */
    private static final class ToolOutcome {
        final String result;
        final boolean denied;

        private ToolOutcome(String result, boolean denied) {
            this.result = result;
            this.denied = denied;
        }

        static ToolOutcome ok(String result) {
            return new ToolOutcome(result, false);
        }

        static ToolOutcome denied(String text) {
            return new ToolOutcome(text, true);
        }
    }

    /**
     * Skill 执行产物:tool result 文本 + 按配置生成的注入消息。
     *
     * <p>仅 skill 路径使用(普通 tool / sub-agent 走 {@code dispatchExecute} 返回 String,不经此类型)。
     * skill 被点选后,产出 tool result(满足 tool-calling 协议)+ 知识注入两条消息。</p>
     */
    private static final class DispatchResult {
        final String toolResultText;
        final List<Message> extraMessages;
        final boolean denied;

        private DispatchResult(String toolResultText, List<Message> extraMessages, boolean denied) {
            this.toolResultText = toolResultText;
            this.extraMessages = extraMessages;
            this.denied = denied;
        }

        static DispatchResult of(String text, List<Message> extra) {
            return new DispatchResult(text, extra, false);
        }

        static DispatchResult denied(String text) {
            return new DispatchResult(text, java.util.Collections.emptyList(), true);
        }
    }
}
