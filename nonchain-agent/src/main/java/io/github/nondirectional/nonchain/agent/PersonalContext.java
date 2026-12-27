package io.github.nondirectional.nonchain.agent;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/**
 * A shareable selection of personal references. Preferences come first, followed by workspace files.
 * Each group is in host priority order. Neither a resource nor its contents are retained here.
 */
public final class PersonalContext implements ContextProvider {
    private final ResourceKey<Workspace> workspace;
    private final List<String> paths;
    private final ResourceKey<LongTermMemory> memory;
    private final List<String> keys;

    private PersonalContext(Builder builder) {
        workspace = builder.workspace;
        paths = builder.paths;
        memory = builder.memory;
        keys = builder.keys;
        if (memory == null && workspace == null) {
            throw new IllegalStateException("Select preferences or workspace files");
        }
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override public ContextSnapshot load(RunContext context) {
        var references = new ArrayList<String>();
        if (memory != null) {
            var store = context.require(memory);
            for (var key : keys) {
                context.cancellation().throwIfCancelled();
                var entry = store.recall(context, key);
                entry.checkOwner(context, key);
                // An absent preference can carry a nonzero version after a deletion.
                var header = "[Preference " + key + ", version " + entry.version();
                references.add(entry.content().map(value -> header + "]\n" + value.text()).orElse(header + ", unset]"));
            }
        }
        if (workspace != null) {
            var store = context.require(workspace);
            for (var path : paths) {
                context.cancellation().throwIfCancelled();
                var file = store.read(context, path);
                file.checkOwner(context, path);
                file.content().ifPresent(value -> references.add("[Workspace " + path + "]\n" + value.text()));
            }
        }
        context.cancellation().throwIfCancelled();
        return ContextSnapshot.of("", references);
    }

    /** Register separately and authorize the specific key and proposed text against the user's consent. */
    public Tool<?, ?> rememberTool() {
        return Tool.operation("remember", "Save a user-approved preference at its displayed version. "
                        + "Use 0 for a new preference. Do not retry on conflict.", Remember.class,
                (context, input) -> update(context, store ->
                        store.remember(context, input.key, input.expectedVersion, input.text)))
                .targets("key", targets()).withSideEffects();
    }

    /** Register only when the user may remove previously stored preferences. */
    public Tool<?, ?> forgetTool() {
        return Tool.operation("forget", "Forget a user-approved preference at its displayed version. "
                        + "Do not retry on conflict.", Forget.class,
                (context, input) -> update(context, store ->
                        store.forget(context, input.key, input.expectedVersion)))
                .targets("key", targets()).withSideEffects();
    }

    private String[] targets() {
        if (memory == null) {
            throw new IllegalStateException("No preferences selected");
        }
        return keys.toArray(String[]::new);
    }

    private ToolResult update(ToolContext context, Function<LongTermMemory, VersionedText.Update> change) {
        var store = context.get(memory);
        if (store.isEmpty()) {
            return ToolDispatcher.UNAVAILABLE;
        }
        return switch (change.apply(store.get())) {
            case APPLIED -> new ToolResult.Success("APPLIED");
            case CONFLICT -> new ToolResult.Failed("VERSION_CONFLICT");
            case DENIED -> new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED);
        };
    }

    private record Remember(String key, long expectedVersion, String text) {
        private Remember {
            if (expectedVersion < 0 || text.isBlank()) {
                throw new IllegalArgumentException("Invalid preference update");
            }
        }

        @Override public String toString() {
            return "Remember[redacted]";
        }
    }

    private record Forget(String key, long expectedVersion) {
        private Forget {
            if (expectedVersion < 0) {
                throw new IllegalArgumentException("Invalid preference version");
            }
        }

        @Override public String toString() {
            return "Forget[redacted]";
        }
    }

    public static final class Builder {
        private ResourceKey<Workspace> workspace;
        private List<String> paths = List.of();
        private ResourceKey<LongTermMemory> memory;
        private List<String> keys = List.of();

        private Builder() {}

        /** Replace the selected files with these relative paths. */
        public Builder workspace(ResourceKey<Workspace> resource, String... files) {
            Objects.requireNonNull(resource, "workspace");
            paths = select(files, PersonalNames::path);
            workspace = resource;
            return this;
        }

        /** Replace the selected preferences and available memory tool targets. */
        public Builder memory(ResourceKey<LongTermMemory> resource, String... names) {
            Objects.requireNonNull(resource, "memory");
            keys = select(names, PersonalNames::name);
            memory = resource;
            return this;
        }

        private static List<String> select(String[] names, Function<String, String> validate) {
            var selection = List.of(names);
            if (selection.isEmpty() || selection.stream().map(validate).distinct().count() != selection.size()) {
                throw new IllegalArgumentException("Select distinct personal data names");
            }
            return selection;
        }

        public PersonalContext build() {
            return new PersonalContext(this);
        }
    }
}
