package io.github.nondirectional.nonchain.agent;

/** Stable public failure categories. Never put provider exceptions or application data here. */
public enum RunFailure {
    MODEL_ERROR,
    WORKER_ERROR,
    DELEGATION_DENIED,
    SESSION_LOAD_ERROR,
    CONTEXT_LOAD_ERROR,
    MODEL_INPUT_UNMEASURABLE,
    CONTEXT_WINDOW_UNAVAILABLE,
    INVALID_TOKEN_BUDGET,
    TOKEN_ESTIMATE_FAILED,
    SESSION_CONFLICT,
    SESSION_WRITE_ERROR,
    EFFECT_RECORD_ERROR,
    TOOL_OUTCOME_UNKNOWN,
    INCOMPLETE_RESPONSE
}
