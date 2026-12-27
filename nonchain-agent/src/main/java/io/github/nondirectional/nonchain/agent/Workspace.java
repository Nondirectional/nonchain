package io.github.nondirectional.nonchain.agent;

import java.util.List;

/**
 * A logical text workspace scoped to the current tenant, user and agent. Implementations must validate
 * paths, ownership and current permissions at the store. Never interpret a model path as a host file.
 */
public interface Workspace {
    /** Only names the caller may both list and read, relative to this owner's workspace. */
    List<String> list(RunContext context);

    /** An absent file still has a version. Denied reads must fail without exposing its existence. */
    VersionedText read(RunContext context, String path);

    /** Only an explicitly authorized, effectful tool may change a file. */
    VersionedText.Update write(ToolContext context, String path, long expectedVersion, String text);

    /** Clear the content and advance the version, even if the file was absent. */
    VersionedText.Update delete(ToolContext context, String path, long expectedVersion);

    /** In-process, concurrent storage. No access to the host filesystem. */
    static Workspace inMemory(PersonalDataPolicy policy) {
        return new InMemoryWorkspace(policy);
    }
}
