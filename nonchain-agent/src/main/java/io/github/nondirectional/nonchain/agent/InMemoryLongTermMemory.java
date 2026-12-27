package io.github.nondirectional.nonchain.agent;

import java.util.Optional;

import static io.github.nondirectional.nonchain.agent.PersonalDataPolicy.Operation.*;

final class InMemoryLongTermMemory implements LongTermMemory {
    private final PersonalTextStore store;

    InMemoryLongTermMemory(PersonalDataPolicy policy) {
        store = new PersonalTextStore(policy);
    }

    @Override public VersionedText recall(RunContext context, String key) {
        return store.read(context, RECALL, PersonalNames.name(key));
    }

    @Override public VersionedText.Update remember(ToolContext context, String key, long expectedVersion, String text) {
        if (text == null || text.isBlank()) {
            throw new IllegalArgumentException("A preference must have content");
        }
        return store.update(context, REMEMBER, PersonalNames.name(key), expectedVersion, Optional.of(text));
    }

    @Override public VersionedText.Update forget(ToolContext context, String key, long expectedVersion) {
        return store.update(context, FORGET, PersonalNames.name(key), expectedVersion, Optional.empty());
    }
}
