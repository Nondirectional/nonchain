package com.non.chain.agent;

/** Loads host-owned context once for an explicitly scoped top-level run. */
@FunctionalInterface
public interface ContextProvider {

    /**
     * Receives the original host run context. Implementations may be called concurrently.
     * Return {@link ContextSnapshot#empty()} when the run has no dynamic context.
     */
    ContextSnapshot load(AgentRunContext context);
}
