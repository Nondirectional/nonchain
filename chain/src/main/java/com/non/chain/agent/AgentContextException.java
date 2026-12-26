package com.non.chain.agent;

import java.util.Objects;
import java.util.OptionalLong;

/** Fixed public diagnostics for advanced Agent requests. */
public final class AgentContextException extends AgentException {

    public enum Code {
        CONTEXT_LOAD_FAILED,
        MODEL_REQUEST_UNSUPPORTED,
        MODEL_REQUEST_FAILED,
        CONTEXT_WINDOW_UNAVAILABLE,
        INVALID_TOKEN_BUDGET,
        TOKEN_ESTIMATE_FAILED,
        INPUT_TOKEN_BUDGET_EXCEEDED,
        RUN_CANCELLED,
        RUN_FAILED
    }

    private final Code code;
    private final long estimatedInputTokens;
    private final long inputLimitTokens;

    public AgentContextException(Code code) {
        this(code, -1, -1);
    }

    AgentContextException(Code code, long estimatedInputTokens, long inputLimitTokens) {
        super(Objects.requireNonNull(code, "code").name(), null);
        this.code = code;
        this.estimatedInputTokens = estimatedInputTokens;
        this.inputLimitTokens = inputLimitTokens;
    }

    public Code code() {
        return code;
    }

    public OptionalLong estimatedInputTokens() {
        return estimatedInputTokens >= 0 ? OptionalLong.of(estimatedInputTokens) : OptionalLong.empty();
    }

    public OptionalLong inputLimitTokens() {
        return inputLimitTokens >= 0 ? OptionalLong.of(inputLimitTokens) : OptionalLong.empty();
    }

    String subAgentMessage() {
        return "[SUBAGENT_FAILED] " + code.name();
    }

    AgentContextException copy() {
        return new AgentContextException(code, estimatedInputTokens, inputLimitTokens);
    }

    static AgentContextException sanitizedRunFailure(Throwable failure) {
        return failure instanceof AgentContextException
                ? ((AgentContextException) failure).copy() : new AgentContextException(Code.RUN_FAILED);
    }
}
