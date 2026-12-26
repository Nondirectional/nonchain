package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.io.NotSerializableException;
import java.io.ObjectOutputStream;
import java.util.List;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.*;

class HostResourcesTest {
    private static final ResourceKey<String> WORKSPACE = ResourceKey.of("workspace-secret", String.class);
    private static final RunIdentity IDENTITY = new RunIdentity("tenant-secret", "user-secret");
    private static final AgentSpec AGENT = AgentSpec.builder().name("test").model(ScriptedChatModel.of()).build();

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(IDENTITY).sessionId("session-secret").input("go");
    }

    private static ToolContext context(RunRequest request) {
        return new ToolContext(new Run(AGENT, request, Session.empty(SessionKey.of(AGENT, request))));
    }

    @Test
    void theOriginalKeyIsRequiredAndEachRequestFreezesItsBindings() {
        var first = new StringBuilder("first");
        var client = ResourceKey.of("client", CharSequence.class);
        var builder = request().resource(WORKSPACE, "handle-secret").resource(client, first);
        var alice = builder.build();
        var bob = builder.resource(WORKSPACE, "another").resource(client, "other").build();
        var context = context(alice);
        assertSame(IDENTITY, context.identity());
        assertEquals(Optional.of("handle-secret"), context.get(WORKSPACE));
        assertEquals("handle-secret", context.require(WORKSPACE));
        assertSame(first, context.require(client));
        assertEquals("another", context(bob).require(WORKSPACE));
        assertEquals(Optional.empty(), context.get(ResourceKey.of("workspace-secret", String.class)));
        var absent = ResourceKey.of("missing-secret", Integer.class);
        assertTrue(context.get(absent).isEmpty());
        var missing = assertThrows(IllegalStateException.class, () -> context.require(absent));
        assertFalse(missing.toString().contains("secret"));
        assertThrows(UnsupportedOperationException.class, alice.resources()::clear);
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void invalidBindingsFailAtRegistrationEvenWhenGenericsAreBypassed() {
        ResourceKey raw = WORKSPACE;
        assertThrows(IllegalArgumentException.class, () -> request().resource(raw, 9));
        assertThrows(IllegalArgumentException.class, () -> request().resource(WORKSPACE, null));
        assertThrows(NullPointerException.class, () -> request().resource(null, "handle-secret"));
        assertThrows(IllegalArgumentException.class, () -> ResourceKey.of("", Integer.class));
        assertThrows(IllegalArgumentException.class, () -> ResourceKey.of("primitive", int.class));
    }

    @Test
    void noHandleInSchemasRepresentationsOrSerialization() throws Exception {
        record Input(String path) {}
        var tool = Tool.define("read", "read", Input.class, String.class, (context, value) -> context.require(WORKSPACE));
        var request = request().resource(WORKSPACE, "handle-secret").build();
        var context = context(request);
        assertFalse(tool.schema().parameters().definition().toString().contains("secret"));
        for (var value : List.of(context, context.session(), context.identity(), request, WORKSPACE)) {
            assertFalse(value.toString().contains("secret"));
            try (var output = new ObjectOutputStream(new ByteArrayOutputStream())) {
                var failure = assertThrows(NotSerializableException.class, () -> output.writeObject(value));
                assertFalse(failure.toString().contains("secret"));
            }
        }
    }

    @Test
    void missingHostInputIsRejectedBeforeDispatch() {
        assertThrows(NullPointerException.class, () -> request().identity(null).build());
        assertThrows(IllegalArgumentException.class, () -> request().sessionId(" ").build());
        try (var runtime = AgentRuntime.builder().build()) {
            assertThrows(NullPointerException.class, () -> runtime.run(AGENT, null));
            assertThrows(NullPointerException.class, () -> runtime.start(AGENT, null, ignored -> {}));
        }
    }
}
