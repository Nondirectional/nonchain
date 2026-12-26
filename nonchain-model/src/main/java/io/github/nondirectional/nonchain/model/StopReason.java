package io.github.nondirectional.nonchain.model;

/** Why the model stopped generating. Run-level outcomes belong to the execution engine. */
public enum StopReason {
    STOP, TOOL_CALLS, LENGTH, CONTENT_FILTER, OTHER
}
