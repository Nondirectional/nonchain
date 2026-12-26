package io.github.nondirectional.nonchain.agent;

/** A concurrent, side-effect-free host policy. Repeated checks must observe current permissions. */
@FunctionalInterface
public interface ToolAuthorization {
    /** Return false to deny. An exception also denies access and its details stay private. */
    boolean allows(ToolAccess access);
}
