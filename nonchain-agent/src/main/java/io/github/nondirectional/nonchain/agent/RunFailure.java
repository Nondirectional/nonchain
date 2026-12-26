package io.github.nondirectional.nonchain.agent;

/** Stable public failure categories. Never put provider exceptions or application data here. */
public enum RunFailure {
    MODEL_ERROR,
    WORKER_ERROR,
    SESSION_LOAD_ERROR,
    SESSION_CONFLICT,
    SESSION_WRITE_ERROR,
    INCOMPLETE_RESPONSE
}
