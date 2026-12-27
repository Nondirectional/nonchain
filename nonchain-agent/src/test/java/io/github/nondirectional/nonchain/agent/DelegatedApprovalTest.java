package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.time.Duration;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.DelegationCatalog.*;
import static io.github.nondirectional.nonchain.agent.ToolApprovalTest.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(20)
class DelegatedApprovalTest {
    private record Mail(String to, String body) {}

    @Test
    void onlyTheParentCanSendAndBothGrantsForTheDraftMustRemainValid() throws Exception {
        for (boolean stream : List.of(false, true)) {
            for (var revoke : List.of("none", DELEGATE, GET_RESULT)) {
                var inbox = new Inbox();
                var revoked = new AtomicBoolean();
                var sent = new CopyOnWriteArrayList<Mail>();
                var events = new CopyOnWriteArrayList<RunEvent>();
                var records = new CopyOnWriteArrayList<ToolEffect>();
                var mail = Tool.define("send", "send", Mail.class, String.class, (ctx, data) -> {
                    sent.add(data);
                    return "sent";
                }).withSideEffects().requiringApproval();
                var writer = ScriptedChatModel.of(SEND, ModelResponse.text("weekly report"));
                var child = child(writer).tools(mail).build();
                var office = ScriptedChatModel.builder().reply(delegate(true))
                        .respond(c -> ModelResponse.tools(List.of(query("read", c.request().messages().getLast().text(), true))))
                        .respond(c -> ModelResponse.tools(List.of(new ToolCall("submit", "send",
                                StoredJson.write(Map.of("to", "team", "body", c.request().messages().getLast().text()))))))
                        .reply(ModelResponse.text("complete")).build();
                var spec = parent(office).delegates(child).tools(mail).build();
                var input = request();
                if (stream) {
                    input.onText(ignored -> {});
                }
                var sessions = new InMemorySessionStore();
                try (var app = AgentRuntime.builder().sessionStore(sessions).authorization(a -> {
                    if (a.toolName().equals("send")) {
                        return a.context().origin().isEmpty();
                    }
                    return !revoked.get() || !a.toolName().equals(revoke) || a.childRunId().isEmpty();
                }).approvalHandler(inbox).toolEffectRecorder((owner, effect) -> records.add(effect)).build()) {
                    var handle = app.start(spec, input.build(), events::add);
                    try {
                        var item = inbox.take();
                        assertEquals(handle.runId(), item.runId());
                        assertEquals(new SessionKey(OWNER, "office", "home"), item.session());
                        assertTrue(item.origin().isEmpty());
                        assertEquals(Map.of("to", "team", "body", "weekly report"), item.arguments());
                        assertEquals(3, item.step());
                        assertEquals(RunStatus.WAITING_APPROVAL, handle.status());
                        assertTrue(sent.isEmpty());
                        assertTrue(records.isEmpty());
                        assertEquals(Message.toolResult("same", "TOOL_NOT_AVAILABLE"),
                                writer.calls().getLast().request().messages().getLast());
                        assertTrue(writer.calls().stream().allMatch(c -> c.streaming() == stream));
                        writer.assertExhausted();
                        revoked.set(true);
                        assertTrue(inbox.answer.complete(item.approve()));
                        assertFalse(inbox.answer.complete(item.approve()));
                        var result = handle.await();
                        assertEquals(RunStatus.COMPLETED, result.children().getFirst().status());
                        assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
                        if (revoke.equals("none")) {
                            assertEquals(RunStatus.COMPLETED, result.status());
                            assertEquals(List.of(new Mail("team", "weekly report")), sent);
                            assertEquals(List.of(ToolEffect.Status.PENDING, ToolEffect.Status.RETURNED),
                                    records.stream().map(ToolEffect::status).toList());
                            assertEquals(1, sessions.load(item.session()).version());
                            assertEquals(Message.toolResult("submit", "sent"),
                                    office.calls().getLast().request().messages().getLast());
                            office.assertExhausted();
                        } else {
                            assertEquals(RunFailure.DELEGATION_DENIED, result.failure().orElseThrow());
                            assertTrue(sent.isEmpty());
                            assertTrue(records.isEmpty());
                            assertEquals(0, sessions.load(item.session()).version());
                            assertEquals(3, office.callCount());
                        }
                    } finally {
                        handle.cancel();
                    }
                }
            }
        }
    }

    @Test
    void childApprovalIdentifiesTheChildAndIsStoppedByParentCancellation() throws Exception {
        for (boolean background : List.of(true, false)) {
            for (boolean cancel : List.of(false, true)) {
                var sends = new AtomicInteger();
                var inbox = new Inbox();
                var writer = ScriptedChatModel.of(SEND, ModelResponse.text("draft"));
                var model = background
                        ? ScriptedChatModel.of(delegate(true), ModelResponse.text("hold"), ModelResponse.text("done"))
                        : ScriptedChatModel.of(foreground(), ModelResponse.text("done"));
                var spec = parent(model).delegates(child(writer).tools(sender(sends)).build()).build();
                try (var app = AgentRuntime.builder().approvalHandler(inbox).authorization(a -> true).build()) {
                    var handle = app.start(spec, request().build(), ignored -> {});
                    try {
                        var item = inbox.take();
                        assertEquals(RunStatus.WAITING_APPROVAL, handle.status());
                        assertEquals(new ChildLink(handle.runId(), item.runId(), 1, 1, background),
                                item.origin().orElseThrow());
                        assertEquals("writer", item.session().agentId());
                        assertEquals(OWNER, item.session().identity());
                        if (cancel) {
                            assertTrue(handle.cancel());
                        } else {
                            inbox.answer.complete(item.approve());
                        }
                        var status = cancel ? RunStatus.CANCELLED : RunStatus.COMPLETED;
                        var result = awaitResult(handle, inbox);
                        assertEquals(status, result.status());
                        assertEquals(status, result.children().getFirst().status());
                        assertEquals(cancel, inbox.answer.complete(item.approve()));
                        assertEquals(cancel ? 0 : 1, sends.get());
                    } finally {
                        handle.cancel();
                    }
                }
            }
        }
    }

    @Test
    void backgroundCollectionTimeoutEndsThePendingChildIndependentlyOfTheInbox() throws Exception {
        var waiting = new CountDownLatch(1);
        var inbox = new Inbox();
        var sends = new AtomicInteger();
        var writer = child(ScriptedChatModel.of(SEND)).tools(sender(sends)).build();
        var model = ScriptedChatModel.builder().reply(delegate(true)).respond(c -> {
            awaitLatch(waiting);
            return ModelResponse.text("collect");
        }).reply(ModelResponse.text("done")).build();
        var spec = parent(model).delegates(writer).build();
        try (var app = AgentRuntime.builder().authorization(a -> true).backgroundWaitTimeout(Duration.ofMillis(25))
                .approvalHandler(item -> {
                    waiting.countDown();
                    return inbox.request(item);
                }).build()) {
            var handle = app.start(spec, request().build(), ignored -> {});
            var result = awaitResult(handle, inbox);
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(RunStatus.CANCELLED, result.children().getFirst().status());
            assertTrue(inbox.answer.complete(inbox.take().approve()));
            assertEquals(0, sends.get());
            model.assertExhausted();
        }
    }

    @Test
    void losingSendAccessDuringTheLastDraftLookupPreventsTheRecordedAction() {
        var recorded = new AtomicBoolean();
        var checkedSend = new AtomicBoolean();
        var lookup = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var revoked = new AtomicBoolean();
        var sends = new AtomicInteger();
        var writer = child(ScriptedChatModel.of(ModelResponse.text("draft"))).build();
        var spec = parent(ScriptedChatModel.of(foreground(), SEND, ModelResponse.text("done")))
                .delegates(writer).tools(sender(sends).withSideEffects()).build();
        try (var app = AgentRuntime.builder().authorization(a -> {
            if (recorded.get() && !a.discovery()) {
                if (a.toolName().equals("send")) {
                    checkedSend.set(true);
                    return !revoked.get();
                }
                if (checkedSend.get() && a.toolName().equals(DELEGATE)) {
                    lookup.countDown();
                    awaitLatch(release);
                }
            }
            return true;
        }).approvalHandler(item -> java.util.concurrent.CompletableFuture.completedFuture(item.approve()))
                .toolEffectRecorder((owner, effect) -> recorded.set(true)).build()) {
            var handle = app.start(spec, request().build(), ignored -> {});
            try {
                awaitLatch(lookup);
                revoked.set(true);
            } finally {
                release.countDown();
            }
            var result = handle.await();
            assertEquals(0, sends.get());
            assertEquals(ToolEffect.Status.NOT_STARTED, result.effects().getFirst().status());
            assertEquals(new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED),
                    result.steps().get(1).toolResults().getFirst().result());
            assertEquals(RunStatus.COMPLETED, result.status());
        }
    }

    @Test
    void aPermanentlyRevokedDraftReleasesOtherPendingApprovalsWithoutCancellingTheRun() throws Exception {
        var first = new Inbox();
        var second = new Inbox();
        var revoked = new AtomicBoolean();
        var sends = new AtomicInteger();
        var terminal = new CountDownLatch(1);
        var batch = ModelResponse.tools(List.of(
                new ToolCall("one", "send", "{}"), new ToolCall("two", "send", "{}")));
        var writer = child(ScriptedChatModel.of(ModelResponse.text("draft"))).build();
        var spec = parent(ScriptedChatModel.of(foreground(), batch))
                .delegates(writer).tools(sender(sends).withSideEffects()).build();
        try (var app = AgentRuntime.builder().maxConcurrentAsyncRuns(1).maxParallelTools(2)
                .authorization(a -> !revoked.get() || !a.toolName().equals(DELEGATE))
                .approvalHandler(item -> (item.position() == 1 ? first : second).request(item)).build()) {
            var handle = app.start(spec, request().build(), event -> {
                if (event instanceof RunEvent.Terminal) {
                    terminal.countDown();
                }
            });
            try {
                var trigger = first.take();
                var late = second.take();
                revoked.set(true);
                first.answer.complete(trigger.approve());
                awaitLatch(terminal);
                var result = handle.await();
                assertEquals(RunStatus.FAILED, result.status());
                assertEquals(RunFailure.DELEGATION_DENIED, result.failure().orElseThrow());
                assertTrue(result.effects().isEmpty());
                assertTrue(second.answer.complete(late.approve()));
                assertEquals(0, sends.get());
                var next = parent(ScriptedChatModel.of(ModelResponse.text("ok"))).build();
                assertEquals(RunStatus.COMPLETED, app.start(next, request().build(), ignored -> {}).await().status());
            } finally {
                handle.cancel();
                second.answer.complete(null);
            }
        }
    }
}
