package io.github.nondirectional.nonchain.agent;

import java.util.List;
import java.util.Optional;

import static io.github.nondirectional.nonchain.agent.PersonalDataPolicy.Operation.*;

final class InMemoryWorkspace implements Workspace {
    private final PersonalTextStore store;

    InMemoryWorkspace(PersonalDataPolicy policy) {
        store = new PersonalTextStore(policy);
    }

    @Override public List<String> list(RunContext context) {
        return store.files(context);
    }

    @Override public VersionedText read(RunContext context, String path) {
        return store.read(context, READ_FILE, PersonalNames.path(path));
    }

    @Override public VersionedText.Update write(ToolContext context, String path, long expectedVersion, String text) {
        return store.update(context, WRITE_FILE, PersonalNames.path(path), expectedVersion, Optional.of(text));
    }

    @Override public VersionedText.Update delete(ToolContext context, String path, long expectedVersion) {
        return store.update(context, DELETE_FILE, PersonalNames.path(path), expectedVersion, Optional.empty());
    }
}
