package io.github.nondirectional.nonchain.agent;

/** Stable public failure categories. Never put provider exceptions or application data here. */
public enum RunFailure {
    MODEL_ERROR,
    INCOMPLETE_RESPONSE,
    UNEXPECTED_TOOL_CALL
}
