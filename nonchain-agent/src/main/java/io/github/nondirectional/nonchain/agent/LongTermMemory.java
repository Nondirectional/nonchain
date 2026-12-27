package io.github.nondirectional.nonchain.agent;

/**
 * Explicitly managed preferences, shared only by one authenticated tenant, user and agent.
 * Implementations must authorize reads and changes separately and persist the source of each live value.
 */
public interface LongTermMemory {
    /** Missing or forgotten entries have no text. Denied reads must fail without exposing their version. */
    VersionedText recall(RunContext context, String key);

    /** Create or correct a preference. Require an effectful tool and the expected version. */
    VersionedText.Update remember(ToolContext context, String key, long expectedVersion, String text);

    /** Remove the value and its provenance without resetting the version. */
    VersionedText.Update forget(ToolContext context, String key, long expectedVersion);

    /** In-process storage. The host supplies the current policy, including consent to each modification. */
    static LongTermMemory inMemory(PersonalDataPolicy policy) {
        return new InMemoryLongTermMemory(policy);
    }
}
