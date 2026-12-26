package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ImagePart;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.io.Serializable;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class RunDefinitionTest {
    private static final RunIdentity ALICE = new RunIdentity("tenant-secret", "alice-secret");

    @Test
    void buildersSnapshotSettingsAndHoldNoMutableConversationState() {
        var model = ScriptedChatModel.of();
        var builder = AgentSpec.builder().name("agent-secret").model(model).instructions("rule-secret");
        var spec = builder.build();
        builder.name("other").instructions("other").model(ScriptedChatModel.of()).maxSteps(1).graceTurns(0);
        assertEquals("agent-secret", spec.name());
        assertSame(model, spec.model());
        assertEquals("rule-secret", spec.instructions());
        assertEquals(10, spec.maxSteps());
        assertEquals(3, spec.graceTurns());

        var input = RunRequest.builder().identity(ALICE).sessionId("session-secret")
                .privateContext(true).input("text-secret");
        var request = input.build();
        input.identity(new RunIdentity("tenant", "bob")).sessionId("other").privateContext(false).input("other");
        assertEquals(ALICE, request.identity());
        assertEquals("text-secret", request.input().text());
        assertTrue(request.privateContext());
        var key = SessionKey.of(spec, request);
        assertEquals(new SessionKey(new RunIdentity("tenant-secret", "alice-secret"),
                "agent-secret", "session-secret"), key);
        var session = Session.empty(key);
        assertEquals(0, session.version());
        assertTrue(session.transcript().entries().isEmpty());
        for (Object value : List.of(spec, request, key, ALICE, session)) {
            assertFalse(value instanceof Serializable);
            assertFalse(value.toString().contains("secret"));
        }
    }

    @Test
    void rejectsMissingScopeOrUntrustedRolesBeforeCallingAModel() {
        var model = ScriptedChatModel.of();
        assertThrows(IllegalArgumentException.class, () -> new RunIdentity(" ", "user"));
        assertThrows(IllegalArgumentException.class, () -> new RunIdentity("tenant", null));
        assertThrows(NullPointerException.class, () -> RunRequest.builder().sessionId("s").input("hi").build());
        assertThrows(IllegalArgumentException.class,
                () -> RunRequest.builder().identity(ALICE).sessionId("").input("hi").build());
        var builder = RunRequest.builder().identity(ALICE).sessionId("s");
        for (var message : List.of(Message.system("elevate"), Message.assistant("guess"),
                Message.toolResult("call", "ok"), Message.user("  "))) {
            assertThrows(IllegalArgumentException.class, () -> builder.input(message).build());
        }
        var image = Message.user(ImagePart.of("image/png", new byte[]{1}));
        assertEquals(image, builder.input(image).build().input());
        var spec = AgentSpec.builder().model(model);
        assertThrows(IllegalArgumentException.class, spec::build);
        spec.name("agent");
        assertThrows(IllegalArgumentException.class, () -> spec.maxSteps(0).build());
        assertThrows(IllegalArgumentException.class, () -> spec.maxSteps(1).graceTurns(-1).build());
        assertThrows(IllegalArgumentException.class, () -> spec.maxSteps(Integer.MAX_VALUE).graceTurns(1).build());
        assertEquals(0, model.callCount());
    }

    @Test
    void keysHaveDistinctComponentsAndSessionsOwnTheirSnapshots() {
        var first = new SessionKey(ALICE, "a:b", "c");
        assertNotEquals(first, new SessionKey(ALICE, "a", "b:c"));
        assertNotEquals(first, new SessionKey(new RunIdentity("tenant-secret", "bob"), "a:b", "c"));
        assertNotEquals(first, new SessionKey(new RunIdentity("elsewhere", "alice-secret"), "a:b", "c"));
        var entries = new ArrayList<>(List.of(Message.user("secret"), Message.assistant("answer")));
        var session = new Session(first, 7, new Transcript(entries));
        entries.clear();
        assertEquals(2, session.transcript().entries().size());
        assertThrows(UnsupportedOperationException.class, session.transcript().entries()::clear);
        assertThrows(IllegalArgumentException.class, () -> new Session(first, -1, session.transcript()));
        assertThrows(IllegalArgumentException.class, () -> new Transcript(List.of(Message.system("untrusted"))));
        assertFalse(session.transcript().toString().contains("secret"));
    }
}
