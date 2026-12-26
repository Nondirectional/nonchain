package io.github.nondirectional.nonchain.agent;

/**
 * Loads private input for one admitted run. Implementations may be called concurrently for different runs.
 * Use only the authenticated scope to select a tenant and user. Do not put user-editable text in instructions.
 */
@FunctionalInterface
public interface ContextProvider {
    ContextSnapshot load(RunContext context) throws Exception;
}
