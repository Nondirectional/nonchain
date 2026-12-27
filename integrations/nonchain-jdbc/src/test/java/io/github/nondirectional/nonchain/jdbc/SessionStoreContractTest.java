package io.github.nondirectional.nonchain.jdbc;

import io.github.nondirectional.nonchain.agent.Session;
import io.github.nondirectional.nonchain.agent.SessionConflictException;
import io.github.nondirectional.nonchain.agent.SessionStore;
import io.github.nondirectional.nonchain.agent.Transcript;
import io.github.nondirectional.nonchain.agent.TranscriptCodec;
import io.github.nondirectional.nonchain.model.ImagePart;
import io.github.nondirectional.nonchain.model.ImageUrlPart;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.TextPart;
import io.github.nondirectional.nonchain.model.ToolCall;
import org.junit.jupiter.api.Test;

import java.net.URI;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class SessionStoreContractTest {
    private final JdbcFixture db = new JdbcFixture();
    private final SessionStore store = db.stores.sessions();

    @Test
    void testGetMessagesEmpty() {
        assertEquals(Session.empty(db.key), store.load(db.key));
        assertThrows(SessionConflictException.class, () -> store.append(db.key, 1, List.of(Message.user("late"))));
        assertEquals(Session.empty(db.key), store.load(db.key));
        assertThrows(NullPointerException.class, () -> store.load(null));
        assertThrows(IllegalArgumentException.class, () -> db.stores.clear(db.key, -1));
    }

    @Test
    void testUpdateAndGetMessages() {
        var entries = List.of(Message.user("你好"), Message.assistant("你好！"));
        assertEquals(1, store.append(db.key, 0, entries));
        var second = db.reopen();
        second.createTables();
        assertEquals(new Session(db.key, 1, new Transcript(entries)), second.sessions().load(db.key));
        assertThrows(SessionConflictException.class, () -> second.sessions().append(db.key, 0, entries));
        assertEquals(entries, store.load(db.key).transcript().entries());
    }

    @Test
    void appendPreservesHistoryUntilExplicitClear() {
        var old = Message.user("旧消息");
        var fresh = Message.user("新消息");
        store.append(db.key, 0, List.of(old));
        assertEquals(2, store.append(db.key, 1, List.of(fresh)));
        assertEquals(List.of(old, fresh), store.load(db.key).transcript().entries());
        assertEquals(3, db.stores.clear(db.key, 2));
        assertEquals(4, store.append(db.key, 3, List.of(fresh)));
        assertEquals(List.of(fresh), store.load(db.key).transcript().entries());
    }

    @Test
    void testDeleteMessages() {
        var entries = List.of(Message.user("消息"));
        assertEquals(1, db.stores.clear(db.key, 0));
        assertThrows(SessionConflictException.class, () -> store.append(db.key, 0, entries));
        store.append(db.key, 1, entries);
        assertThrows(SessionConflictException.class, () -> db.stores.clear(db.key, 1));
        assertEquals(3, db.stores.clear(db.key, 2));
        assertEquals(new Session(db.key, 3, new Transcript(List.of())), db.reopen().sessions().load(db.key));
        assertThrows(SessionConflictException.class, () -> store.append(db.key, 2, entries));
    }

    @Test
    void testConversationIsolation() {
        var keys = db.scopes();
        for (int i = 0; i < keys.size(); i++) {
            var key = keys.get(i);
            assertEquals(Session.empty(key), store.load(key));
            store.append(key, 0, List.of(Message.user("消息 " + i)));
        }
        db.stores.clear(db.key, 1);
        for (int i = 1; i < keys.size(); i++) {
            var found = db.reopen().sessions().load(keys.get(i));
            assertEquals(keys.get(i), found.key());
            assertEquals(List.of(Message.user("消息 " + i)), found.transcript().entries());
        }
    }

    @Test
    void testToolCallsRoundTrip() {
        var call = new ToolCall("call-1", "get_weather", "{\"city\":\"北京\"}");
        var request = Message.assistant("", List.of(call));
        var entries = List.of(Message.user("北京天气"), request,
                Message.toolResult("call-1", "晴天"), Message.assistant("北京今天晴天"));
        assertThrows(IllegalArgumentException.class, () -> store.append(db.key, 0, List.of(request)));
        store.append(db.key, 0, entries);
        assertEquals(entries, db.reopen().sessions().load(db.key).transcript().entries());
    }

    @Test
    void systemMessagesStayOutOfHistory() {
        var instruction = Message.system("你是助手");
        assertEquals(instruction, TranscriptCodec.decodeMessage(TranscriptCodec.encodeMessage(instruction)));
        var history = List.of(Message.user("你好"));
        store.append(db.key, 0, history);
        assertThrows(IllegalArgumentException.class,
                () -> store.append(db.key, 1, List.of(instruction, Message.user("新的问题"))));
        assertEquals(new Session(db.key, 1, new Transcript(history)), store.load(db.key));
    }

    @Test
    void testMessageOrderPreserved() {
        var entries = List.of(Message.user("第1条"), Message.assistant("第1回复"), Message.user("第2条"),
                Message.assistant("第2回复"), Message.user("第3条"));
        store.append(db.key, 0, entries.subList(0, 2));
        store.append(db.key, 1, entries.subList(2, 4));
        store.append(db.key, 2, entries.subList(4, 5));
        assertEquals(entries, db.reopen().sessions().load(db.key).transcript().entries());
    }

    @Test
    void largeBinaryImagesAndUnpairedSurrogatesSurviveDatabaseEncoding() {
        var entries = List.of(Message.user(new TextPart("🎨\u0000\uD800"), ImagePart.of("image/png", new byte[80_000]),
                new ImageUrlPart(URI.create("https://example.invalid/image"))));
        store.append(db.key, 0, entries);
        assertEquals(entries, db.reopen().sessions().load(db.key).transcript().entries());
    }
}
