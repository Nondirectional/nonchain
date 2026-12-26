package com.non.chain.agent;

/**
 * 授权决策。宿主传入的 code/message 仅作私有诊断，框架不将其透传给模型、事件、Trace 或日志；
 * 框架只输出固定的公开拒绝码与安全提示（见 {@link ToolAuthorizationException}）。
 */
public final class ToolAuthorizationDecision {

    private final boolean allowed;
    private final String diagnosticCode;
    private final String diagnosticMessage;

    private ToolAuthorizationDecision(boolean allowed, String diagnosticCode, String diagnosticMessage) {
        this.allowed = allowed;
        this.diagnosticCode = diagnosticCode;
        this.diagnosticMessage = diagnosticMessage;
    }

    public static ToolAuthorizationDecision allow() {
        return new ToolAuthorizationDecision(true, null, null);
    }

    public static ToolAuthorizationDecision deny(String code, String message) {
        return new ToolAuthorizationDecision(false, code, message);
    }

    public boolean allowed() {
        return allowed;
    }

    /** 私有诊断，不对外暴露。 */
    String diagnosticCode() {
        return diagnosticCode;
    }

    /** 私有诊断，不对外暴露。 */
    String diagnosticMessage() {
        return diagnosticMessage;
    }
}
