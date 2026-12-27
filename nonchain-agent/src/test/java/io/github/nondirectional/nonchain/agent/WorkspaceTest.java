package io.github.nondirectional.nonchain.agent;

import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.PersonalDataPolicy.Operation.*;
import static io.github.nondirectional.nonchain.agent.PersonalTestContext.*;
import static io.github.nondirectional.nonchain.agent.VersionedText.Update.*;
import static org.junit.jupiter.api.Assertions.*;

class WorkspaceTest {
    private static final String FILE = "notes/偏好.md";

    @Test
    void pathsAreRelativeAndCanonicalAcrossAllOperations() {
        var policy = new AtomicInteger();
        var store = Workspace.inMemory((ctx, op, name) -> {
            policy.incrementAndGet();
            return true;
        });
        var ctx = editor(HOME);
        for (var invalid : List.of("", " ", ".", "..", ".hidden", "/x", "/etc/passwd", "a/../b", "a/./b",
                "a//b", "C:/a", "a\\b", "\\\\host\\x", "a/", "b.", "x\0y", "x\ny", "x%2Fy", "x?y", "a:b",
                "file:///file", "a／b", "．．/a", "Ａfile", "x\u202ey", "a".repeat(256), "a/".repeat(512) + "x")) {
            assertThrows(IllegalArgumentException.class, () -> store.read(ctx, invalid));
            assertThrows(IllegalArgumentException.class, () -> store.write(ctx, invalid, 0, "data"));
            assertThrows(IllegalArgumentException.class, () -> store.delete(ctx, invalid, 0));
        }
        assertEquals(0, policy.get());
        assertEquals(List.of(), store.list(ctx));
        assertEquals(APPLIED, store.write(ctx, FILE, 0, "data"));
        assertEquals(APPLIED, store.write(ctx, "USER.md", 0, ""));
        assertEquals(APPLIED, store.write(ctx, "dir-2/u_1.md", 0, "text"));
        var names = store.list(ctx);
        assertEquals(List.of("USER.md", "dir-2/u_1.md", FILE), names);
        assertThrows(UnsupportedOperationException.class, names::clear);
        assertEquals("", store.read(ctx, "USER.md").content().orElseThrow().text());
        assertEquals(VersionedText.missing(ctx, "user.md"), store.read(ctx, "user.md"));
    }

    @Test
    void changingSessionsKeepsFilesButNotOtherOwnersAndReadsCannotMutateSnapshots() {
        var store = Workspace.inMemory((ctx, op, name) -> true);
        var a = editor(HOME);
        var another = editor(new SessionKey(new RunIdentity("tenant", "alice"), "reader", "new"));
        assertEquals(APPLIED, store.write(a, FILE, 0, "secret-original"));
        var initial = store.read(another, FILE);
        assertEquals(1, initial.version());
        assertEquals(FILE, initial.name());
        assertEquals(ALICE, initial.identity());
        assertEquals(HOME.agentId(), initial.agentId());
        assertEquals(a.runId(), initial.content().orElseThrow().runId());
        assertEquals("home", initial.content().orElseThrow().sessionId());
        assertFalse((initial.toString() + initial.content() + store).contains("secret-"));
        for (var other : List.of(new SessionKey(new RunIdentity("tenant", "bob"), "reader", "home"),
                new SessionKey(new RunIdentity("different", "alice"), "reader", "home"),
                new SessionKey(ALICE, "different", "home"))) {
            var b = editor(other);
            assertTrue(store.list(b).isEmpty());
            assertEquals(VersionedText.missing(b, FILE), store.read(b, FILE));
            assertEquals(CONFLICT, store.delete(b, FILE, 1));
            assertEquals(APPLIED, store.write(b, FILE, 0, "other"));
            assertEquals("other", store.read(b, FILE).content().orElseThrow().text());
            assertEquals(initial, store.read(a, FILE));
        }
        assertEquals(APPLIED, store.write(another, FILE, 1, "new"));
        assertEquals(CONFLICT, store.write(a, FILE, 1, "stale"));
        assertEquals("secret-original", initial.content().orElseThrow().text());
        assertEquals(APPLIED, store.delete(a, FILE, 2));
        assertTrue(store.list(another).isEmpty());
        var deleted = store.read(another, FILE);
        assertEquals(3, deleted.version());
        assertTrue(deleted.content().isEmpty());
        assertEquals(CONFLICT, store.write(a, FILE, 0, "stale"));
        assertEquals(APPLIED, store.write(a, FILE, 3, "recreated"));
        assertEquals(CONFLICT, store.delete(another, FILE, 3));
        assertEquals(4, store.read(a, FILE).version());
    }

    @Test
    void listingRequiresBothGrantsAndRejectionsNeverDiscloseTextOrExistence() {
        var ctx = editor(HOME);
        var scopes = new ArrayList<RunContext>();
        var removals = new ArrayList<String>();
        var store = Workspace.inMemory((owner, op, name) -> {
            scopes.add(owner);
            if (op == DELETE_FILE) {
                removals.add(name);
            }
            if (op == DELETE_FILE || op == READ_FILE && name.equals("private")) {
                return false;
            }
            if (op == READ_FILE && name.equals("error")) {
                throw new AssertionError("secret-policy");
            }
            return op != LIST_FILE || !name.equals("unlisted");
        });
        for (String name : List.of("visible", "private", "error", "unlisted")) {
            assertEquals(APPLIED, store.write(ctx, name, 0, "secret-file"));
        }
        assertEquals(List.of("visible"), store.list(ctx));
        for (String hidden : List.of("private", "error")) {
            var error = assertThrows(SecurityException.class, () -> store.read(editor(HOME), hidden));
            assertFalse(error.toString().contains("secret"));
            assertEquals(DENIED, store.delete(editor(HOME), hidden, 999));
        }
        assertEquals("secret-file", store.read(ctx, "unlisted").content().orElseThrow().text());
        assertEquals(DENIED, store.delete(editor(HOME), "unlisted", 1));
        assertEquals(1, store.read(ctx, "unlisted").version());
        assertEquals(List.of("private", "error", "unlisted"), removals);
        for (var owner : scopes) {
            assertSame(ctx.identity(), owner.identity());
            assertEquals(HOME, owner.session());
            assertTrue(owner.privateContext());
            assertFalse(owner instanceof ToolContext);
        }
    }

    @Test
    void directCallsRequirePrivateContextAndAnEffectfulWriter() {
        var store = Workspace.inMemory((ctx, op, name) -> true);
        var publicTool = context(HOME, false, true);
        var ordinaryTool = context(HOME, true, false);
        assertThrows(SecurityException.class, () -> store.read(publicTool, FILE));
        assertThrows(SecurityException.class, () -> store.list(publicTool));
        assertEquals(DENIED, store.write(publicTool, FILE, 0, "value"));
        assertEquals(DENIED, store.write(ordinaryTool, FILE, 0, "value"));
        assertEquals(DENIED, store.delete(ordinaryTool, FILE, 0));
        assertEquals(0, store.read(ordinaryTool, FILE).version());
        assertThrows(IllegalArgumentException.class, () -> store.delete(editor(HOME), FILE, -1));
    }
}
