package com.non.chain.agent;

import com.non.chain.tool.ToolRegistry;

import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Set;

/**
 * 单次 Agent run 内的授权助手：持有原子发布的不可变发现快照，组合发现交集与执行策略检查。
 *
 * <p>执行授权语义：
 * {@code toolName ∈ 本轮发现允许集合 ∧ (targetName == null ∨ targetName ∈ 本轮允许目标集合)
 * ∧ (targetId == null ∨ 属于本次 run 且目标名允许)
 * ∧ (非控制工具 ∨ 该控制工具的允许目标集合包含该记录目标名)
 * ∧ Policy.check(执行请求).allowed()}。</p>
 */
final class RunAuthorization {

    private static final class Snapshot {
        final Set<String> allowedTools;
        final Set<String> allowedTargets;
        final Map<String, Set<String>> controlTargets;

        Snapshot(Set<String> allowedTools, Set<String> allowedTargets,
                 Map<String, Set<String>> controlTargets) {
            this.allowedTools = Collections.unmodifiableSet(new HashSet<>(allowedTools));
            this.allowedTargets = Collections.unmodifiableSet(new HashSet<>(allowedTargets));
            Map<String, Set<String>> controlCopy = new HashMap<>();
            for (Map.Entry<String, Set<String>> e : controlTargets.entrySet()) {
                controlCopy.put(e.getKey(), Collections.unmodifiableSet(new HashSet<>(e.getValue())));
            }
            this.controlTargets = Collections.unmodifiableMap(controlCopy);
        }
    }

    private final AgentRunContext context;
    private volatile Snapshot snapshot = new Snapshot(
            Collections.emptySet(), Collections.emptySet(), Collections.emptyMap());

    RunAuthorization(AgentRunContext context) {
        this.context = context;
    }

    AgentRunContext context() {
        return context;
    }

    void snapshot(Set<String> allowedTools, Set<String> allowedTargets,
                  Map<String, Set<String>> controlTargets) {
        this.snapshot = new Snapshot(allowedTools, allowedTargets, controlTargets);
    }

    Set<String> allowedTargets() {
        return snapshot.allowedTargets;
    }

    /** 发现阶段检查：策略 Pure/幂等，抛异常按拒绝处理。 */
    boolean allowsDiscovery(String toolName, String targetName) {
        if (context == null || toolName == null) {
            return false;
        }
        try {
            return context.policy()
                    .check(ToolAuthorizationRequest.forDiscovery(toolName, targetName, context))
                    .allowed();
        } catch (Exception e) {
            return false;
        }
    }

    /**
     * 执行检查：返回 null 表示放行，否则返回固定公开拒绝码。
     * 快照引用一次读入（原子不可变），保证本轮检查内目标集合一致。
     */
    String checkExecution(String toolName, String targetName, String targetId,
                          String toolCallId, String arguments,
                          BackgroundSubAgentManager manager) {
        if (context == null) {
            return null;
        }
        Snapshot s = snapshot;
        if (toolName == null || !s.allowedTools.contains(toolName)) {
            return ToolAuthorizationException.CODE_NOT_AVAILABLE;
        }

        String effectiveTarget = targetName;
        boolean controlTool = isControlTool(toolName);
        if (controlTool) {
            if (targetId == null || manager == null) {
                return ToolAuthorizationException.CODE_TARGET_NOT_FOUND;
            }
            SubAgentRecord record = manager.findRecord(targetId);
            if (record == null) {
                return ToolAuthorizationException.CODE_TARGET_NOT_FOUND;
            }
            if (effectiveTarget == null) {
                effectiveTarget = record.name();
            } else if (!effectiveTarget.equals(record.name())) {
                return ToolAuthorizationException.CODE_TARGET_NOT_ALLOWED;
            }
        }

        if (effectiveTarget != null && !s.allowedTargets.contains(effectiveTarget)) {
            return ToolAuthorizationException.CODE_TARGET_NOT_ALLOWED;
        }
        if (controlTool) {
            Set<String> allowedForControl = s.controlTargets.getOrDefault(toolName, Collections.emptySet());
            if (!allowedForControl.contains(effectiveTarget)) {
                return ToolAuthorizationException.CODE_TARGET_NOT_ALLOWED;
            }
        }

        try {
            ToolAuthorizationDecision decision = context.policy().check(
                    ToolAuthorizationRequest.forExecution(toolName, effectiveTarget, targetId,
                            toolCallId, arguments, context));
            if (decision == null || !decision.allowed()) {
                return ToolAuthorizationException.CODE_DENIED;
            }
            return null;
        } catch (Exception e) {
            // 私有诊断与异常原因一律不透传
            return ToolAuthorizationException.CODE_AUTH_ERROR;
        }
    }

    static boolean isControlTool(String toolName) {
        return ToolRegistry.GET_RESULT_TOOL_NAME.equals(toolName)
                || ToolRegistry.STEER_TOOL_NAME.equals(toolName);
    }

    /** 隐式投递授权：按原委派工具名、记录目标名、原调用 ID 与原始参数检查最新策略与快照目标集合。 */
    String checkImplicitDelivery(String delegationToolName, String targetName,
                                 String targetId, String toolCallId, String arguments,
                                 BackgroundSubAgentManager manager) {
        if (context == null) {
            return null;
        }
        Snapshot s = snapshot;
        if (targetId == null || manager == null || manager.findRecord(targetId) == null) {
            return ToolAuthorizationException.CODE_TARGET_NOT_FOUND;
        }
        if (!s.allowedTargets.contains(targetName)) {
            return ToolAuthorizationException.CODE_TARGET_NOT_ALLOWED;
        }
        String tool = delegationToolName != null ? delegationToolName : targetName;
        if (!s.allowedTools.contains(tool)) {
            return ToolAuthorizationException.CODE_NOT_AVAILABLE;
        }
        try {
            ToolAuthorizationDecision decision = context.policy().check(
                    ToolAuthorizationRequest.forExecution(tool, targetName, targetId,
                            toolCallId, arguments, context));
            if (decision == null || !decision.allowed()) {
                return ToolAuthorizationException.CODE_DENIED;
            }
            return null;
        } catch (Exception e) {
            return ToolAuthorizationException.CODE_AUTH_ERROR;
        }
    }
}
