package io.github.nondirectional.nonchain.agent;

/** Trusted host policy. Only the returned value can be stored. Return null to omit a field. */
@FunctionalInterface
public interface TracePolicy {
    enum Field { SYSTEM, USER, ANSWER, TOOL_NAME, TOOL_ARGUMENTS, TOOL_RESULT }

    /** May run concurrently. Throwing discards all recorded content for this run. */
    String redact(SessionKey owner, Field field, String value);
}
