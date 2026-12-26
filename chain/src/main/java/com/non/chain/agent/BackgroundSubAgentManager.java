package com.non.chain.agent;

import com.non.chain.Message;
import com.non.chain.callback.ChainCallbackUtil;
import com.non.chain.callback.ChainTrace;
import com.non.chain.memory.ChatMemoryStore;
import com.non.chain.provider.LLM;
import com.non.chain.tool.ToolRegistry;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedDeque;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.Map;
import java.util.Deque;
import java.util.concurrent.CompletableFuture;
import java.util.function.Consumer;

/**
 * 后台子代理管理器(D1/D2/D3/D4/D6 核心编排器)。
 *
 * <p>管理一次父 agent run() 内的后台子代理派发、并发队列、完成结果收集与轮末 join。
 * 生命周期绑定在单次 run() 内(D2):{@link #close()} 取消未完成任务并关闭线程池。</p>
 *
 * <p>由父 Agent 的 doRunWithLoop 入口创建,通过 {@link #spawn} 派发后台子代理,
 * {@link #joinCompleted()} 轮末消费已完成结果,{@link #awaitAll(long)} Complete 前强制等待,
 * {@link #getResult} / {@link #steer} 支持 get_subagent_result / steer_subagent 工具。</p>
 */
public class BackgroundSubAgentManager implements AutoCloseable {

    /** 后台子代理立即返回的 tool result 文本模板 */
    private static final String SPAWN_RESULT_TEMPLATE =
            "后台子代理已派发,id=%s,名称=\"%s\"。用 get_subagent_result 查询结果或等待自动 join。";

    private final Agent parentAgent;
    private final ExecutorService bgExecutor;
    private final int maxRunning;
    private final int spawnCeiling;
    private final Consumer<AgentEvent> eventSink;
    private final long awaitTimeoutMs;
    private final String traceId;
    private final RunAuthorization initialAuthorization;
    private final RunModelContext modelContext;
    private final boolean parentStreaming;

    private final Map<String, SubAgentRecord> running = new ConcurrentHashMap<>();
    private final Deque<QueuedSpawn> pending = new ConcurrentLinkedDeque<>();
    private final List<SubAgentRecord> completedUnconsumed = new CopyOnWriteArrayList<>();
    private final Map<String, SubAgentRecord> allRecords = new ConcurrentHashMap<>();
    private int totalSpawned = 0;
    private volatile boolean closed = false;

    public BackgroundSubAgentManager(Agent parentAgent, int maxRunning, int spawnCeiling,
                                     ExecutorService bgExecutor, Consumer<AgentEvent> eventSink,
                                     long awaitTimeoutMs) {
        this(parentAgent, maxRunning, spawnCeiling, bgExecutor, eventSink, awaitTimeoutMs,
                ChainTrace.get(), null);
    }

    /** scoped 构造：捕获父 traceId 供后台 worker 关联，不把身份放进 ThreadLocal。 */
    BackgroundSubAgentManager(Agent parentAgent, int maxRunning, int spawnCeiling,
                              ExecutorService bgExecutor, Consumer<AgentEvent> eventSink,
                              long awaitTimeoutMs, String traceId, RunAuthorization initialAuthorization) {
        this(parentAgent, maxRunning, spawnCeiling, bgExecutor, eventSink, awaitTimeoutMs,
                traceId, initialAuthorization, RunModelContext.LEGACY, eventSink != null);
    }

    BackgroundSubAgentManager(Agent parentAgent, int maxRunning, int spawnCeiling,
                              ExecutorService bgExecutor, Consumer<AgentEvent> eventSink,
                              long awaitTimeoutMs, String traceId, RunAuthorization initialAuthorization,
                              RunModelContext modelContext, boolean parentStreaming) {
        this.parentAgent = parentAgent;
        this.maxRunning = maxRunning;
        this.spawnCeiling = spawnCeiling;
        this.bgExecutor = bgExecutor != null ? bgExecutor
                : Executors.newFixedThreadPool(maxRunning);
        this.eventSink = eventSink;
        this.awaitTimeoutMs = awaitTimeoutMs;
        this.traceId = traceId;
        this.initialAuthorization = initialAuthorization;
        this.modelContext = modelContext;
        this.parentStreaming = parentStreaming;
    }

    RunModelContext modelContext() {
        return modelContext;
    }

    boolean parentStreaming() {
        return parentStreaming;
    }

    /** 仅查询本次 run 内的后台记录；返回 null 表示伪造或跨 run ID。 */
    SubAgentRecord findRecord(String id) {
        return id == null ? null : allRecords.get(id);
    }

    /**
     * spawn 一个后台子代理(D4 含熔断 + 队列)。立即返回 tool result,不阻塞。
     *
     * @param parentToolCallId 触发本次委派的父 tool-call id
     * @param def            子代理定义
     * @param task           委派任务
     * @param assistantMsg   触发本次委派的父 assistant 消息
     * @param parentSnapshot 父消息链快照(只读)
     * @param parentRunId    父 run() 标识(用于 conversationId)
     * @return 给父 LLM 的即时 tool result
     */
    /** 向后兼容入口：未关联父 tool-call。 */
    public synchronized String spawn(SubAgentDefinition def, String task, Message assistantMsg,
                                     List<Message> parentSnapshot, String parentRunId) {
        return spawn(null, def, task, assistantMsg, parentSnapshot, parentRunId);
    }

    public synchronized String spawn(String parentToolCallId, SubAgentDefinition def, String task, Message assistantMsg,
                                     List<Message> parentSnapshot, String parentRunId) {
        return spawnScoped(parentToolCallId, def, task, assistantMsg, parentSnapshot, parentRunId,
                initialAuthorization, def.name(), task, null);
    }

    /** scoped spawn：在创建记录/派发前，对具体子代理目标与本次 run 再次授权。 */
    synchronized String spawnScoped(String parentToolCallId, SubAgentDefinition def, String task,
                                    Message assistantMsg, List<Message> parentSnapshot, String parentRunId,
                                    RunAuthorization auth, String exposedToolName,
                                    String spawnArguments, AgentRunContext runContext) {
        if (auth != null) {
            String code = auth.checkExecution(exposedToolName, def.name(), null,
                    parentToolCallId, spawnArguments, this);
            if (code != null) {
                return ToolAuthorizationException.formatDenial(code);
            }
        }
        return spawnInternal(parentToolCallId, def, task, assistantMsg, parentSnapshot, parentRunId,
                auth, exposedToolName, spawnArguments, runContext);
    }

    private synchronized String spawnInternal(String parentToolCallId, SubAgentDefinition def, String task,
                                              Message assistantMsg, List<Message> parentSnapshot,
                                              String parentRunId, RunAuthorization auth,
                                              String exposedToolName, String spawnArguments,
                                              AgentRunContext runContext) {
        if (closed) {
            return "后台管理器已关闭,拒绝新任务";
        }
        // D4 熔断
        if (totalSpawned >= spawnCeiling) {
            return "已达后台派发上限(" + spawnCeiling + "),拒绝新任务。请用 get_subagent_result 等待现有任务。";
        }
        totalSpawned++;

        CompletableFuture<SubAgentResult> future = new CompletableFuture<>();
        SubAgentRecord record = new SubAgentRecord(def.name(), task, parentToolCallId, future);
        record.delegationToolName(exposedToolName);
        record.delegationArguments(spawnArguments);
        allRecords.put(record.id(), record);
        emit(new AgentEvent.SubAgentSpawned(record.id(), def.name(), task, true));

        // D4 运行上限:超了进队列,否则立即提交
        if (running.size() < maxRunning) {
            submitToExecutor(record, def, task, assistantMsg, parentSnapshot, parentRunId,
                    auth, exposedToolName, spawnArguments, runContext);
        } else {
            pending.addLast(new QueuedSpawn(record, def, task, assistantMsg, parentSnapshot, parentRunId,
                    auth, exposedToolName, spawnArguments, runContext));
        }
        return String.format(SPAWN_RESULT_TEMPLATE, record.id(), def.name());
    }

    /** 提交后台任务到 executor */
    private void submitToExecutor(SubAgentRecord record, SubAgentDefinition def, String task,
                                  Message assistantMsg, List<Message> parentSnapshot, String parentRunId,
                                  RunAuthorization auth, String exposedToolName,
                                  String spawnArguments, AgentRunContext runContext) {
        running.put(record.id(), record);
        if (auth == null) {
            // legacy 保持原生命周期：同步在调用线程发 SubAgentStarted（spawn 返回前）
            emit(new AgentEvent.SubAgentStarted(record.id(), def.name()));
        }
        bgExecutor.submit(() -> {
            String prevTrace = ChainTrace.get();
            if (traceId != null) {
                ChainTrace.set(traceId);
            }
            try {
                if (closed || record.future().isCancelled()) {
                    record.cancelBeforeStart();
                    onTaskDone(record);
                    return;
                }
                // worker 线性化点：实际启动子代理 LLM/工具前，基于原快照与最新策略复查。
                // 已接受的记录与 SubAgentSpawned 不回滚，但撤销时绝不伪发 SubAgentStarted/Completed。
                if (auth != null) {
                    String code = auth.checkExecution(exposedToolName, def.name(), null,
                            record.parentToolCallId(), spawnArguments, this);
                    if (code != null) {
                        String fixed = ToolAuthorizationException.formatDenial(code);
                        record.prepareDenied(fixed);
                        onTaskDone(record);
                        record.completeDenied(fixed);
                        emit(new AgentEvent.ToolDenied(record.parentToolCallId(), exposedToolName,
                                code, ToolAuthorizationException.safeHint(code)));
                        emit(new AgentEvent.SubAgentFailed(record.id(), def.name(),
                                ToolAuthorizationException.denied(code)));
                        return;
                    }
                }
                if (auth != null) {
                    emit(new AgentEvent.SubAgentStarted(record.id(), def.name()));
                }
                RunModelContext childModel = modelContext.forSubAgent(def)
                        .withCancellation(record.future()::isCancelled);
                SubAgentResult sr = parentAgent.executeBackgroundSubAgentScoped(
                        runContext, record, def, task, assistantMsg, parentSnapshot, parentRunId, this::emit, childModel);
                record.markCompleted(sr);
                onTaskDone(record);
                emit(new AgentEvent.SubAgentCompleted(record.id(), def.name(),
                        sr.status(), truncate(sr.content(), 200)));
            } catch (Exception | Error failure) {
                if (failure instanceof Error && !modelContext.privateContext()) {
                    throw (Error) failure;
                }
                Throwable reported = modelContext.privateContext()
                        ? AgentContextException.sanitizedRunFailure(failure) : failure;
                record.markFailed(reported);
                onTaskDone(record);
                emit(new AgentEvent.SubAgentFailed(record.id(), def.name(), reported));
            } finally {
                if (prevTrace != null) {
                    ChainTrace.set(prevTrace);
                } else {
                    ChainTrace.clear();
                }
            }
        });
    }

    /** 任务完成回调：在锁内原子完成「移出 running + 排空 pending」，避免 running 瞬时为空被 close。 */
    private synchronized void onTaskDone(SubAgentRecord record) {
        if (!record.resultConsumed()) {
            completedUnconsumed.add(record);
        }
        running.remove(record.id());
        drainPending();
    }

    /** drain 等待队列(有 slot 时提交下一个) */
    private void drainPending() {
        while (running.size() < maxRunning && !pending.isEmpty()) {
            QueuedSpawn q = pending.pollFirst();
            if (q != null) {
                submitToExecutor(q.record, q.def, q.task, q.assistantMsg, q.parentSnapshot, q.parentRunId,
                        q.auth, q.exposedToolName, q.spawnArguments, q.runContext);
            }
        }
    }

    /**
     * 轮末 join(D3):收集已完成未消费的结果,合并成 JoinResult。
     * 不阻塞,不 spawn 新任务(死循环防护)。
     */
    /** 向后兼容 joinCompleted（无授权过滤）。 */
    public JoinResult joinCompleted() {
        return joinCompleted(null);
    }

    JoinResult joinCompleted(RunAuthorization auth) {
        List<SubAgentRecord> completed = new ArrayList<>(completedUnconsumed);
        if (completed.isEmpty()) {
            return JoinResult.empty();
        }
        List<SubAgentRecord> batch = new ArrayList<>();
        java.util.Map<String, String> overrides = new java.util.HashMap<>();
        for (SubAgentRecord r : completed) {
            if (!r.resultConsumed()) {
                batch.add(r);
                String code = auth != null
                        ? auth.checkImplicitDelivery(r.delegationToolName(), r.name(), r.id(),
                                r.parentToolCallId(), r.delegationArguments(), this)
                        : null;
                if (code != null) {
                    // 被拒记录只注入固定安全说明、不泄露原结果，并标记已消费避免重复 join
                    overrides.put(r.id(), ToolAuthorizationException.formatDenial(code));
                    emit(new AgentEvent.ToolDenied(r.parentToolCallId(),
                            r.delegationToolName() != null ? r.delegationToolName() : r.name(),
                            code, ToolAuthorizationException.safeHint(code)));
                }
                r.markConsumed();
            }
        }
        // Workers may complete more tasks during authorization of this batch.
        completedUnconsumed.removeAll(completed);
        return auth == null ? new JoinResult(batch, false)
                : JoinResult.ofFiltered(batch, overrides, false);
    }

    /**
     * Complete 前强制等待(D3):阻塞直到所有后台完成或超时。
     * 超时后强制取消未完成的,允许 Complete。
     */
    public JoinResult awaitAll(long timeoutMs) {
        return awaitAll(timeoutMs, null);
    }

    JoinResult awaitAll(long timeoutMs, RunAuthorization auth) {
        // 循环等待直到队列与运行集合都排空或超时（不持 manager 锁阻塞，避免死锁）
        long deadline = System.currentTimeMillis() + timeoutMs;
        while (hasRunning() && System.currentTimeMillis() < deadline) {
            List<SubAgentRecord> snapshot;
            synchronized (this) {
                snapshot = new ArrayList<>(running.values());
            }
            if (snapshot.isEmpty()) {
                Thread.yield();
                continue;
            }
            for (SubAgentRecord r : snapshot) {
                long remain = deadline - System.currentTimeMillis();
                if (remain <= 0) break;
                try {
                    r.future().get(remain, TimeUnit.MILLISECONDS);
                } catch (Exception ignored) {
                    // 超时或中断:继续
                }
            }
        }
        boolean timeout = hasRunning();
        if (timeout) {
            synchronized (this) {
                for (SubAgentRecord r : new ArrayList<>(running.values())) {
                    r.future().cancel(true);
                    running.remove(r.id());
                }
                // 超时后尚未启动的排队任务不再拉起，避免后续 drain 在超时后启动或永久滞留
                QueuedSpawn q;
                while ((q = pending.pollFirst()) != null) {
                    q.record.cancelBeforeStart();
                }
            }
        }
        return joinCompleted(auth);
    }

    /**
     * get_subagent_result 后端(D3)。
     *
     * @param id   子代理 id
     * @param wait 是否阻塞等待完成
     * @return 结果文本(含状态信息)
     */
    public String getResult(String id, boolean wait) {
        return getResult(id, wait, false);
    }

    String getResultForTool(String id, boolean wait) {
        return getResult(id, wait, true);
    }

    private String getResult(String id, boolean wait, boolean preserveRequestFailure) {
        SubAgentRecord record = allRecords.get(id);
        if (record == null) {
            return "未找到后台子代理: " + id;
        }
        if (!awaitResult(record, wait)) {
            return waitFailure(record);
        }
        return consumeResult(record, preserveRequestFailure);
    }

    private boolean awaitResult(SubAgentRecord record, boolean wait) {
        if (!wait || record.isDone()) {
            return true;
        }
        try {
            record.future().get(awaitTimeoutMs, TimeUnit.MILLISECONDS);
            return true;
        } catch (ExecutionException e) {
            // Fixed advanced request failures remain deliverable terminal results.
            return e.getCause() instanceof AgentContextException;
        } catch (Exception e) {
            return false;
        }
    }

    private String waitFailure(SubAgentRecord record) {
        return "等待后台子代理 \"" + record.name() + "\" 超时或中断。当前状态: " + record.status();
    }

    private String consumeResult(SubAgentRecord record, boolean preserveRequestFailure) {
        record.markConsumed();
        if (!record.isDone()) {
            return "子代理 \"" + record.name() + "\" 仍在运行(id=" + record.id() + ")。请稍后再查。";
        }
        if (preserveRequestFailure && record.requestFailureCode() != null) {
            throw new AgentContextException(record.requestFailureCode());
        }
        String result = record.result() != null ? record.result() : "(无输出)";
        return "子代理 \"" + record.name() + "\" [" + record.status() + "] id=" + record.id() + ":\n" + result;
    }

    /** steer_subagent 后端(D6):注入转向消息到子代理 steer 队列 */
    public String steer(String id, String message) {
        SubAgentRecord r = allRecords.get(id);
        if (r == null) {
            return "未找到后台子代理: " + id;
        }
        if (r.isDone()) {
            return "子代理 \"" + r.name() + "\" 已完成,无法 steer";
        }
        // 优先桥接到运行中的 child Agent(直接进 child 内部队列)
        Agent child = r.childAgent();
        if (child != null) {
            try {
                child.steer(message);
                emit(new AgentEvent.SubAgentSteered(id, message));
                return "已向后台子代理 \"" + r.name() + "\" 注入转向消息";
            } catch (Exception ignored) {
                // child 不支持 steer 或已结束,回退到 record 队列
            }
        }
        r.pendingSteers().add(message);
        emit(new AgentEvent.SubAgentSteered(id, message));
        return "已向后台子代理 \"" + r.name() + "\" 注入转向消息";
    }

    /** scoped getResult：开始与等待完成后（markConsumed 前）均重新授权，拒绝只返回固定安全文本。 */
    String getResultScoped(String id, boolean wait, RunAuthorization auth, String arguments, String toolCallId) {
        SubAgentRecord r = allRecords.get(id);
        if (r == null) {
            return ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_TARGET_NOT_FOUND);
        }
        String code = controlCheck(auth, ToolRegistry.GET_RESULT_TOOL_NAME, r, id, arguments, toolCallId);
        if (code != null) {
            return ToolAuthorizationException.formatDenial(code);
        }
        if (!awaitResult(r, wait)) {
            return waitFailure(r);
        }
        // 等待完成后再次检查，避免等待期间动态撤销仍消费并泄露结果
        code = controlCheck(auth, ToolRegistry.GET_RESULT_TOOL_NAME, r, id, arguments, toolCallId);
        if (code != null) {
            return ToolAuthorizationException.formatDenial(code);
        }
        return consumeResult(r, true);
    }

    /** scoped steer：在调用与入队前按本次 run 记录与当前策略复查。 */
    String steerScoped(String id, String message, RunAuthorization auth, String arguments, String toolCallId) {
        SubAgentRecord r = allRecords.get(id);
        if (r == null) {
            return ToolAuthorizationException.formatDenial(ToolAuthorizationException.CODE_TARGET_NOT_FOUND);
        }
        String code = controlCheck(auth, ToolRegistry.STEER_TOOL_NAME, r, id, arguments, toolCallId);
        if (code != null) {
            return ToolAuthorizationException.formatDenial(code);
        }
        if (r.isDone()) {
            return "子代理 \"" + r.name() + "\" 已完成,无法 steer";
        }
        Agent child = r.childAgent();
        if (child != null) {
            try {
                child.steer(message);
                emit(new AgentEvent.SubAgentSteered(id, message));
                return "已向后台子代理 \"" + r.name() + "\" 注入转向消息";
            } catch (Exception ignored) {
                // 回退到 record 队列前再查一次
            }
        }
        code = controlCheck(auth, ToolRegistry.STEER_TOOL_NAME, r, id, arguments, toolCallId);
        if (code != null) {
            return ToolAuthorizationException.formatDenial(code);
        }
        r.pendingSteers().add(message);
        emit(new AgentEvent.SubAgentSteered(id, message));
        return "已向后台子代理 \"" + r.name() + "\" 注入转向消息";
    }

    private String controlCheck(RunAuthorization auth, String toolName, SubAgentRecord r,
                                String id, String arguments, String toolCallId) {
        if (auth == null) {
            return null;
        }
        return auth.checkExecution(toolName, r.name(), r.id(), toolCallId, arguments, this);
    }

    /** 是否有未完成的后台任务 */
    public synchronized boolean hasRunning() {
        return !running.isEmpty() || !pending.isEmpty();
    }

    /** run() 结束清理(D2):取消未完成 + 关闭线程池 */
    @Override
    public void close() {
        synchronized (this) {
            closed = true;
            for (SubAgentRecord r : new ArrayList<>(running.values())) {
                r.future().cancel(true);
            }
            running.clear();
            pending.clear();
            bgExecutor.shutdown();
        }
        try {
            bgExecutor.awaitTermination(2, TimeUnit.SECONDS);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
        }
    }

    private void emit(AgentEvent event) {
        if (eventSink != null) {
            try {
                eventSink.accept(event);
            } catch (Exception ignored) {
                // 事件发射异常不影响主流程
            }
        }
    }

    private static String truncate(String s, int max) {
        if (s == null) return "";
        return s.length() <= max ? s : s.substring(0, max) + "...";
    }

    /** 队列中的待执行 spawn */
    private static class QueuedSpawn {
        final SubAgentRecord record;
        final SubAgentDefinition def;
        final String task;
        final Message assistantMsg;
        final List<Message> parentSnapshot;
        final String parentRunId;
        final RunAuthorization auth;
        final String exposedToolName;
        final String spawnArguments;
        final AgentRunContext runContext;

        QueuedSpawn(SubAgentRecord record, SubAgentDefinition def, String task,
                    Message assistantMsg, List<Message> parentSnapshot, String parentRunId,
                    RunAuthorization auth, String exposedToolName, String spawnArguments,
                    AgentRunContext runContext) {
            this.record = record;
            this.def = def;
            this.task = task;
            this.assistantMsg = assistantMsg;
            this.parentSnapshot = parentSnapshot;
            this.parentRunId = parentRunId;
            this.auth = auth;
            this.exposedToolName = exposedToolName;
            this.spawnArguments = spawnArguments;
            this.runContext = runContext;
        }
    }
}
