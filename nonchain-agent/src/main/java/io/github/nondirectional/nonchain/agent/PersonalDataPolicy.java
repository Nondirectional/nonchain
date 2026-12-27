package io.github.nondirectional.nonchain.agent;

/**
 * A concurrent host policy for one named file or memory in the authenticated user's agent scope.
 * Independent of tool discovery and execution. Consult current grants without performing side effects.
 * Host stores should pass {@link RunContext#withoutToolAccess()} to the policy.
 */
@FunctionalInterface
public interface PersonalDataPolicy {
    enum Operation { LIST_FILE, READ_FILE, WRITE_FILE, DELETE_FILE, RECALL, REMEMBER, FORGET }

    /** A denial or policy failure must never disclose the current value or its version. */
    boolean allows(RunContext context, Operation operation, String name);
}
