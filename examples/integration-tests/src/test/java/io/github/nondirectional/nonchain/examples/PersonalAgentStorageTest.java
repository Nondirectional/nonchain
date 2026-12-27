package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.math.BigInteger;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.CopyOnWriteArrayList;

import static io.github.nondirectional.nonchain.examples.PersonalHost.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class PersonalAgentStorageTest {
    private static final String DRINK = "secret-tea";
    private static final String INPUT = "secret-original-question";
    private static final String ANSWER = "secret-recorded";
    private static final ResourceKey<LongTermMemory> MEMORY = ResourceKey.of("preference", LongTermMemory.class);
    private static final PersonalContext PERSONAL = PersonalContext.builder().memory(MEMORY, "drink").build();

    @Test
    void preferenceSurvivesReopenButTheOriginalChatAndForeignWriteAccessDoNotFollowIt() throws Exception {
        for (var mode : MODES) {
            var host = new PersonalHost(mode);
            var owner = home(host);
            var slot = PreferenceSlot.create(host.source, owner);
            var saved = save(host, owner, slot, false);
            var db = host.reopen();
            var original = db.sessions().load(owner);
            assertEquals(1, original.version());
            assertEquals(Message.user(INPUT), original.transcript().entries().getFirst());
            assertEquals(Message.assistant(ANSWER), original.transcript().entries().getLast());

            var next = new SessionKey(owner.identity(), owner.agentId(), "another");
            var output = host.channels();
            var model = host.model(request -> {
                String text = body(request.messages());
                assertTrue(request.privateContext());
                assertTrue(text.contains("[Preference drink, version 1]"));
                assertTrue(text.contains(DRINK));
                assertFalse(text.contains(INPUT) || text.contains(ANSWER));
                return answer(DRINK);
            });
            try (var runtime = host.runtime().contextProvider(PERSONAL).build()) {
                var recall = output.request(next, "recall").resource(MEMORY, slot.reopen()).build();
                var result = runtime.run(assistant(next, model), recall);
                output.verify(next, result, RunStatus.COMPLETED, units(1));
                assertEquals(DRINK, result.output());
                assertTrue(result.effects().isEmpty());
            }
            assertEquals(List.of(Message.user("recall"), Message.assistant(DRINK)),
                    db.sessions().load(next).transcript().entries());
            assertTrue(db.traces().find(next, saved.runId()).isEmpty());
            for (var foreign : List.of(
                    new SessionKey(host.identity("bob"), owner.agentId(), owner.sessionId()),
                    new SessionKey(new RunIdentity("second-" + owner.identity().tenantId(), "alice"),
                            owner.agentId(), owner.sessionId()),
                    new SessionKey(owner.identity(), "different", owner.sessionId()))) {
                assertEquals(Session.empty(foreign), db.sessions().load(foreign));
                assertTrue(db.traces().find(foreign, saved.runId()).isEmpty());
                foreignAccess(host, foreign, slot.reopen());
                assertEquals(original, db.sessions().load(owner));
                checkPreference(slot, owner, saved);
            }
        }
    }

    @Test
    void staleAnswerNeverPublishesSuccessOrReplaysTheAlreadyCommittedEffect() throws Exception {
        for (var mode : MODES) {
            var host = new PersonalHost(mode);
            var owner = home(host);
            var slot = PreferenceSlot.create(host.source, owner);
            var result = save(host, owner, slot, true);
            assertEquals(RunFailure.SESSION_CONFLICT, result.failure().orElseThrow());
            var actual = host.reopen().sessions().load(owner);
            assertEquals(1, actual.version());
            assertEquals(List.of(Message.user("concurrent"), Message.assistant("winner")),
                    actual.transcript().entries());
            checkPreference(slot, owner, result);
        }
    }

    private static SessionKey home(PersonalHost host) {
        return new SessionKey(host.identity("alice"), "personal", "home");
    }

    private static AgentSpec assistant(SessionKey key, ChatModel model) {
        return AgentSpec.builder().name(key.agentId()).model(model)
                .tools(PERSONAL.rememberTool(), PERSONAL.forgetTool()).build();
    }

    private static ToolCall saveCall(String value) {
        return new ToolCall("save", "remember", """
                {"key":"drink","expectedVersion":0,"text":"%s"}
                """.formatted(value));
    }

    private static boolean approved(ToolAccess access) {
        var consent = access.context().get(PreferenceSlot.CONSENT);
        return access.toolName().equals("remember") && access.target().filter("drink"::equals).isPresent()
                && consent.isPresent() && (access.discovery() || BigInteger.ZERO.equals(
                access.arguments().get("expectedVersion")) && consent.get().equals(access.arguments().get("text")));
    }

    private static RunResult save(PersonalHost host, SessionKey key, PreferenceSlot slot, boolean conflict) {
        var output = host.channels();
        var calls = new CopyOnWriteArrayList<ModelRequest>();
        var receipts = new CopyOnWriteArrayList<ToolEffect>();
        var otherVersions = new CopyOnWriteArrayList<Long>();
        var model = host.model(request -> {
            calls.add(request);
            if (calls.size() == 1) {
                assertTrue(body(request.messages()).contains("version 0, unset"));
                return calls(saveCall(DRINK));
            }
            assertEquals(Message.toolResult("save", "APPLIED"), request.messages().getLast());
            return answer(ANSWER);
        });
        var input = output.request(key, INPUT).resource(MEMORY, slot)
                .resource(PreferenceSlot.CONSENT, DRINK).onEvent(event -> {
                    output.events.add(event);
                    if (conflict && event instanceof RunEvent.ModelFinished done && done.reason() == StopReason.STOP) {
                        otherVersions.add(host.reopen().sessions().append(key, 0,
                                List.of(Message.user("concurrent"), Message.assistant("winner"))));
                    }
                }).build();
        try (var runtime = host.runtime().contextProvider(PERSONAL).authorization(PersonalAgentStorageTest::approved)
                .toolEffectRecorder((owner, effect) -> {
                    if (owner.equals(key)) receipts.add(effect);
                }).build()) {
            var result = runtime.run(assistant(key, model), input);
            output.verify(key, result, conflict ? RunStatus.FAILED : RunStatus.COMPLETED, units(2));
            assertEquals(ANSWER, result.output());
            assertEquals(2, calls.size());
            assertEquals(conflict ? List.of(1L) : List.of(), otherVersions);
            assertEquals(1, slot.updates.get());
            assertEquals(1, result.effects().size());
            var effect = result.effects().getFirst();
            assertEquals(ToolEffect.Status.RETURNED, effect.status());
            assertEquals("remember", effect.toolName());
            assertEquals(List.of(new ToolEffect(result.runId(), 1, 1, "remember", ToolEffect.Status.PENDING,
                    effect.idempotencyKey()), effect), receipts);
            checkPreference(slot, key, result);
            return result;
        }
    }

    private static void checkPreference(PreferenceSlot slot, SessionKey owner, RunResult saved) {
        var source = new VersionedText.Content(DRINK, owner.sessionId(), saved.runId());
        assertEquals(new VersionedText(owner.identity(), owner.agentId(), "drink", 1, Optional.of(source)),
                slot.reopen().stored());
    }

    private static void foreignAccess(PersonalHost host, SessionKey key, PreferenceSlot slot) {
        // Intentionally give the wrong binding to another authenticated caller.
        var read = host.channels();
        var calls = new CopyOnWriteArrayList<ModelRequest>();
        var model = host.model(request -> {
            calls.add(request);
            return answer("unexpected");
        });
        try (var runtime = host.runtime().contextProvider(PERSONAL).build()) {
            var input = read.request(key, "recall").resource(MEMORY, slot).build();
            var result = runtime.run(assistant(key, model), input);
            read.verify(key, result, RunStatus.FAILED, Optional.empty());
            assertEquals(RunFailure.CONTEXT_LOAD_ERROR, result.failure().orElseThrow());
            assertTrue(calls.isEmpty());
        }
        // Even an allowed tool with consent to edit the caller's own data cannot change the bound owner's row.
        var write = host.channels();
        var attempted = host.model(request -> {
            assertFalse(body(request.messages()).contains(DRINK));
            if (request.messages().getLast().role() == Message.Role.USER) {
                return calls(saveCall("other"), new ToolCall("delete", "forget",
                        "{\"key\":\"drink\",\"expectedVersion\":1}"));
            }
            return answer("denied");
        });
        var input = write.request(key, "edit").resource(MEMORY, slot).resource(PreferenceSlot.CONSENT, "other").build();
        try (var runtime = host.runtime().authorization(access -> approved(access)
                || access.toolName().equals("forget") && access.target().filter("drink"::equals).isPresent()).build()) {
            var result = runtime.run(assistant(key, attempted), input);
            write.verify(key, result, RunStatus.COMPLETED, units(2));
            var denial = new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED);
            assertEquals(List.of(new ToolAction("save", denial), new ToolAction("delete", denial)),
                    result.steps().getFirst().toolResults());
            assertEquals(2, result.effects().size());
            assertTrue(result.effects().stream().allMatch(effect -> effect.status() == ToolEffect.Status.RETURNED));
            assertEquals(1, slot.updates.get());
            assertEquals(1, slot.deletions.get());
            assertFalse(body(host.reopen().sessions().load(key).transcript().entries()).contains(DRINK));
        }
    }

    @Test
    void anotherApprovedCreateAtVersionZeroCannotOverwriteTheOriginalSource() throws Exception {
        for (var mode : MODES) {
            var host = new PersonalHost(mode);
            var owner = home(host);
            var slot = PreferenceSlot.create(host.source, owner);
            var first = save(host, owner, slot, false);
            var next = new SessionKey(owner.identity(), owner.agentId(), "retry");
            var output = host.channels();
            var memory = slot.reopen();
            var model = host.model(request -> {
                var last = request.messages().getLast();
                if (last.role() == Message.Role.USER) return calls(saveCall("other"));
                assertEquals(Message.toolResult("save", "VERSION_CONFLICT"), last);
                return answer("unchanged");
            });
            var input = output.request(next, "create").resource(MEMORY, memory)
                    .resource(PreferenceSlot.CONSENT, "other").build();
            try (var runtime = host.runtime().contextProvider(PERSONAL)
                    .authorization(PersonalAgentStorageTest::approved).build()) {
                var result = runtime.run(assistant(next, model), input);
                output.verify(next, result, RunStatus.COMPLETED, units(2));
                assertEquals("unchanged", result.output());
                assertEquals(1, memory.updates.get());
                assertEquals(new ToolResult.Failed("VERSION_CONFLICT"),
                        result.steps().getFirst().toolResults().getFirst().result());
            }
            checkPreference(slot, owner, first);
        }
    }
}
