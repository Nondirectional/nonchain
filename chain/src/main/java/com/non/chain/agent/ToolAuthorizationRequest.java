package com.non.chain.agent;

import java.util.Objects;

/**
 * 授权请求：发现与执行共用同一谓词，且携带具体代理目标与 run 内记录标识。
 *
 * <p>{@link #targetName()} 对应 DIRECT 子代理名、DELEGATE 解析后的 agentName、
 * 后台记录实际子代理名；{@link #targetId()} 对应后台 record id，仅在同一 run 内有效。</p>
 */
public final class ToolAuthorizationRequest {

    private final String toolName;
    private final String targetName;
    private final String targetId;
    private final String toolCallId;
    private final String arguments;
    private final AgentRunContext runContext;
    private final boolean discovery;

    private ToolAuthorizationRequest(String toolName, String targetName, String targetId,
                                     String toolCallId, String arguments,
                                     AgentRunContext runContext, boolean discovery) {
        this.toolName = toolName;
        this.targetName = targetName;
        this.targetId = targetId;
        this.toolCallId = toolCallId;
        this.arguments = arguments;
        this.runContext = Objects.requireNonNull(runContext, "runContext 不能为空");
        this.discovery = discovery;
    }

    public static ToolAuthorizationRequest forDiscovery(String toolName, String targetName,
                                                        AgentRunContext runContext) {
        return new ToolAuthorizationRequest(toolName, targetName, null, null, null, runContext, true);
    }

    public static ToolAuthorizationRequest forExecution(String toolName, String targetName,
                                                        String targetId, String toolCallId,
                                                        String arguments, AgentRunContext runContext) {
        return new ToolAuthorizationRequest(toolName, targetName, targetId, toolCallId, arguments, runContext, false);
    }

    public String toolName() {
        return toolName;
    }

    public String targetName() {
        return targetName;
    }

    public String targetId() {
        return targetId;
    }

    public String toolCallId() {
        return toolCallId;
    }

    public String arguments() {
        return arguments;
    }

    public AgentRunContext runContext() {
        return runContext;
    }

    public boolean discovery() {
        return discovery;
    }
}
