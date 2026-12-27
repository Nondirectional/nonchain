package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.ToolApprovalTest.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ApprovalConcurrencyTest {
    private static final ModelResponse PAIR = ModelResponse.tools(List.of(
            new ToolCall("first", "send", "{}"), new ToolCall("second", "send", "{}")));

    @Test
    void onePendingItemKeepsTheGroupWaitingEvenAfterALaterPositionFinishes() throws Exception {
        var one = new Inbox();
        var two = new Inbox();
        var sends = new AtomicInteger();
        var later = new CountDownLatch(1);
        var model = ScriptedChatModel.of(PAIR, ModelResponse.text("done"));
        var spec = parent(model).tools(sender(sends).withSideEffects()).build();
        try (var app = AgentRuntime.builder().maxParallelTools(2).authorization(a -> true)
                .approvalHandler(r -> (r.position() == 1 ? one : two).request(r)).build()) {
            var handle = app.start(spec, request().build(), event -> {
                if (event instanceof RunEvent.ToolFinished finished && finished.position() == 2) {
                    later.countDown();
                }
            });
            try {
                var first = one.take();
                var second = two.take();
                assertEquals(0, sends.get());
                assertEquals(RunStatus.WAITING_APPROVAL, handle.status());
                assertTrue(two.answer.complete(second.approve()));
                awaitLatch(later);
                assertEquals(1, sends.get());
                assertEquals(RunStatus.WAITING_APPROVAL, handle.status());
                one.answer.complete(first.reject());
                var result = handle.await();
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(List.of(new ToolAction("first", new ToolResult.Denied(ToolResult.DenialCode.TOOL_DENIED)),
                        new ToolAction("second", new ToolResult.Success("sent"))), result.steps().getFirst().toolResults());
                assertEquals(List.of(2), result.effects().stream().map(ToolEffect::position).toList());
                assertEquals(1, sends.get());
                model.assertExhausted();
            } finally {
                handle.cancel();
            }
        }
    }

    @Test
    void concurrentRepliesCompeteForTheSameDecisionAndNeverRunTheHandlerTwice() throws Exception {
        var inbox = new Inbox();
        var sends = new AtomicInteger();
        var spec = parent(ScriptedChatModel.of(SEND, ModelResponse.text("done"))).tools(sender(sends)).build();
        try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(inbox).build();
             var pool = Executors.newVirtualThreadPerTaskExecutor()) {
            var handle = app.start(spec, request().build(), ignored -> {});
            var item = inbox.take();
            var start = new CountDownLatch(1);
            var wins = new AtomicInteger();
            var work = java.util.stream.IntStream.range(0, 12).mapToObj(i -> pool.submit(() -> {
                awaitLatch(start);
                if (inbox.answer.complete(item.approve())) {
                    wins.incrementAndGet();
                }
            })).toList();
            start.countDown();
            for (var reply : work) {
                reply.get();
            }
            assertEquals(RunStatus.COMPLETED, handle.await().status());
            assertEquals(1, sends.get());
            assertEquals(1, wins.get());
        }
    }

    @Test
    void failureOfAnEffectStopsAnUnrelatedWaitAndDiscardsItsLateAnswer() throws Exception {
        var inbox = new Inbox();
        var sends = new AtomicInteger();
        var failing = Tool.define("fail", "fail", Empty.class, String.class, (ctx, input) -> {
            inbox.take();
            throw new IllegalStateException("unknown outcome");
        }).withSideEffects();
        var batch = ModelResponse.tools(List.of(new ToolCall("a", "send", "{}"), new ToolCall("b", "fail", "{}")));
        var spec = parent(ScriptedChatModel.of(batch)).tools(sender(sends), failing).build();
        try (var app = AgentRuntime.builder().authorization(a -> true).maxParallelTools(2).approvalHandler(inbox).build()) {
            var handle = app.start(spec, request().build(), ignored -> {});
            var result = awaitResult(handle, inbox);
            assertEquals(RunStatus.FAILED, handle.status());
            assertEquals(RunFailure.TOOL_OUTCOME_UNKNOWN, result.failure().orElseThrow());
            assertEquals(ToolEffect.Status.UNKNOWN, result.effects().getFirst().status());
            assertTrue(inbox.answer.complete(inbox.take().approve()));
            assertEquals(0, sends.get());
        }
    }

    @Test
    void cancellationFreesTheSlotAndClosePreservesAdmittedWorkOnABorrowedSingleThread() throws Exception {
        var one = new Inbox();
        var two = new Inbox();
        var sends = new AtomicInteger();
        var model = ScriptedChatModel.of(SEND, SEND, ModelResponse.text("done"));
        var spec = parent(model).tools(sender(sends)).build();
        var input = request().build();
        try (var executor = Executors.newSingleThreadExecutor()) {
            var app = AgentRuntime.builder().authorization(a -> true).executor(executor).maxConcurrentAsyncRuns(1)
                    .approvalHandler(r -> (one.received.isDone() ? two : one).request(r)).build();
            try (app) {
                var first = app.start(spec, input, ignored -> {});
                var earlier = one.take();
                assertThrows(RejectedExecutionException.class, () -> app.start(spec, input, ignored -> {}));
                first.cancel();
                assertEquals(RunStatus.CANCELLED, awaitResult(first, one).status());
                var next = app.start(spec, input, ignored -> {});
                var current = two.take();
                app.close();
                assertThrows(IllegalStateException.class, () -> app.start(spec, input, ignored -> {}));
                one.answer.complete(earlier.approve());
                assertEquals(RunStatus.WAITING_APPROVAL, next.status());
                assertEquals(0, sends.get());
                two.answer.complete(current.approve());
                assertEquals(RunStatus.COMPLETED, awaitResult(next, two).status());
                assertEquals(1, sends.get());
            } finally {
                one.answer.complete(null);
                two.answer.complete(null);
            }
            assertEquals("usable", executor.submit(() -> "usable").get());
        }
    }

    @Test
    void anIndividualRefusalDoesNotStopAnUnrelatedApproval() throws Exception {
        var one = new Inbox();
        var two = new Inbox();
        var denied = new CountDownLatch(1);
        var sends = new AtomicInteger();
        var spec = parent(ScriptedChatModel.of(PAIR, ModelResponse.text("done"))).tools(sender(sends)).build();
        try (var app = AgentRuntime.builder().authorization(a -> true).maxParallelTools(2)
                .approvalHandler(item -> (item.position() == 1 ? one : two).request(item)).build()) {
            var handle = app.start(spec, request().build(), event -> {
                if (event instanceof RunEvent.ToolDenied) {
                    denied.countDown();
                }
            });
            try {
                var first = one.take();
                var second = two.take();
                one.answer.complete(first.reject());
                awaitLatch(denied);
                assertEquals(RunStatus.WAITING_APPROVAL, handle.status());
                two.answer.complete(second.approve());
                assertEquals(RunStatus.COMPLETED, handle.await().status());
                assertEquals(1, sends.get());
            } finally {
                handle.cancel();
            }
        }
    }
}
