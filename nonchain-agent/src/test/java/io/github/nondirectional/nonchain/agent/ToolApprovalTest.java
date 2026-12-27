package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class ToolApprovalTest {
    static final ModelResponse SEND = call("same", "send");

    static Tool<Empty, String> sender(AtomicInteger sends) {
        return Tool.define("send", "send", Empty.class, String.class, (ctx, data) -> {
            sends.incrementAndGet();
            return "sent";
        }).requiringApproval();
    }

    static final class Inbox implements ApprovalHandler {
        final CompletableFuture<ApprovalRequest> received = new CompletableFuture<>();
        final CompletableFuture<ApprovalDecision> answer = new CompletableFuture<>();

        @Override
        public CompletableFuture<ApprovalDecision> request(ApprovalRequest item) {
            received.complete(item);
            return answer;
        }

        ApprovalRequest take() throws Exception {
            return received.get(5, TimeUnit.SECONDS);
        }
    }

    static RunResult awaitResult(RunHandle handle, Inbox... pending) {
        var terminal = new CountDownLatch(1);
        var subscription = handle.subscribe(event -> {
            if (event instanceof RunEvent.Terminal) {
                terminal.countDown();
            }
        });
        try {
            awaitLatch(terminal);
            return handle.await();
        } finally {
            subscription.close();
            if (terminal.getCount() != 0) {
                handle.cancel();
                for (var inbox : pending) {
                    inbox.answer.complete(null);
                }
            }
        }
    }

    @Test
    void resumeIsInPlaceAfterTheLastGuardAndBeforeStartingAnOperation() throws Exception {
        for (boolean stream : List.of(false, true)) {
            var inbox = new Inbox();
            var sends = new AtomicInteger();
            var guards = new AtomicInteger();
            var transitions = new CopyOnWriteArrayList<ToolEffect.Status>();
            var events = new CopyOnWriteArrayList<RunEvent>();
            var model = ScriptedChatModel.of(SEND, ModelResponse.text("done"));
            var spec = parent(model).tools(sender(sends).withSideEffects()).build();
            var input = request();
            var text = new StringBuilder();
            if (stream) {
                input.onText(text::append);
            }
            try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(inbox)
                    .beforeToolCall(a -> guards.incrementAndGet() == 1)
                    .toolEffectRecorder((owner, effect) -> transitions.add(effect.status())).build()) {
                var handle = app.start(spec, input.build(), events::add);
                try {
                    var item = inbox.take();
                    assertEquals(handle.runId(), item.runId());
                    assertEquals(RunStatus.WAITING_APPROVAL, handle.status());
                    assertEquals(1, guards.get());
                    assertTrue(events.stream().noneMatch(RunEvent.ToolStarted.class::isInstance));
                    assertEquals(1, model.callCount());
                    assertEquals(0, sends.get());
                    assertTrue(transitions.isEmpty());
                    assertTrue(handle.steer("follow up"));
                    assertTrue(inbox.answer.complete(item.approve()));
                    assertFalse(inbox.answer.complete(item.approve()));
                    assertFalse(inbox.answer.complete(item.reject()));
                    var result = handle.await();
                    assertEquals(RunStatus.COMPLETED, handle.status());
                    assertEquals(handle.runId(), result.runId());
                    assertEquals(List.of(ToolEffect.Status.PENDING, ToolEffect.Status.RETURNED), transitions);
                    assertEquals(1, sends.get());
                    assertEquals(1, guards.get());
                    assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
                    assertEquals(1, events.stream().filter(RunEvent.ToolStarted.class::isInstance).count());
                    var messages = model.calls().getLast().request().messages();
                    assertEquals(Message.toolResult("same", "sent"), messages.get(messages.size() - 2));
                    assertEquals(Message.user("follow up"), messages.getLast());
                    assertEquals(stream ? "done" : "", text.toString());
                    assertTrue(model.calls().stream().allMatch(c -> c.streaming() == stream));
                    model.assertExhausted();
                } finally {
                    handle.cancel();
                }
            }
        }
    }

    @Test
    void refusalAndBrokenOrMissingChannelsAreSafePairedDenials() {
        var cancelled = new CompletableFuture<ApprovalDecision>();
        cancelled.cancel(true);
        var channels = new ArrayList<ApprovalHandler>();
        channels.add(r -> CompletableFuture.completedFuture(r.reject()));
        channels.add(null);
        channels.add(r -> null);
        channels.add(r -> CompletableFuture.completedFuture(null));
        channels.add(r -> CompletableFuture.completedFuture(new ApprovalDecision()));
        channels.add(r -> { throw new IllegalStateException("private"); });
        channels.add(r -> CompletableFuture.failedFuture(new AssertionError("private")));
        channels.add(r -> cancelled);
        for (var channel : channels) {
            var builder = AgentRuntime.builder().authorization(a -> true);
            if (channel != null) {
                builder.approvalHandler(channel);
            }
            var events = new ArrayList<RunEvent>();
            var sends = new AtomicInteger();
            var after = new AtomicInteger();
            var model = ScriptedChatModel.of(SEND, ModelResponse.text("done"));
            var spec = parent(model).tools(sender(sends).withSideEffects()).build();
            var code = channel == channels.getFirst() ? TOOL_DENIED : TOOL_AUTH_ERROR;
            try (var app = builder.afterToolCall((a, value) -> {
                after.incrementAndGet();
                return value;
            }).build()) {
                var result = app.run(spec, request().onEvent(events::add).build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(List.of(new ToolAction("same", new ToolResult.Denied(code))),
                        result.steps().getFirst().toolResults());
                assertEquals(Message.toolResult("same", code.name()), model.calls().getLast().request().messages().getLast());
                assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 1, 1, code)),
                        events.stream().filter(RunEvent.ToolDenied.class::isInstance).toList());
                assertTrue(events.stream().noneMatch(RunEvent.ToolStarted.class::isInstance));
                assertTrue(result.effects().isEmpty());
                assertEquals(0, sends.get());
                assertEquals(0, after.get());
                model.assertExhausted();
            }
        }
        assertThrows(NullPointerException.class, () -> AgentRuntime.builder().approvalHandler(null));
    }

    @Test
    void cancellationLeavesTheHostStageAloneAndCannotBeReversedByALateAnswer() throws Exception {
        for (boolean external : List.of(false, true)) {
            var cancelled = new AtomicBoolean();
            var inbox = new Inbox();
            var sends = new AtomicInteger();
            var events = new CopyOnWriteArrayList<RunEvent>();
            var spec = parent(ScriptedChatModel.of(SEND)).tools(sender(sends)).build();
            try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(inbox).build()) {
                var handle = app.start(spec, request().cancellation(cancelled::get).build(), events::add);
                var item = inbox.take();
                if (external) {
                    cancelled.set(true);
                } else {
                    assertTrue(handle.cancel());
                }
                var result = awaitResult(handle, inbox);
                assertEquals(RunStatus.CANCELLED, result.status());
                assertTrue(inbox.answer.complete(item.approve()));
                assertSame(result, handle.await());
                assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
                assertTrue(events.stream().noneMatch(RunEvent.ToolStarted.class::isInstance));
                assertEquals(0, sends.get());
            }
        }
    }

    /** A JVM adapter can throw an undeclared checked exception while registering a callback. */
    @SuppressWarnings("unchecked")
    private static <T, E extends Throwable> T raise(Throwable failure) throws E {
        throw (E) failure;
    }

    @Test
    void anInterruptedDependencyOnlyDeniesItsOwnAction() {
        for (var source : List.of("request", "register", "stage")) {
            var sends = new AtomicInteger();
            var batch = ModelResponse.tools(List.of(
                    new ToolCall("one", "send", "{}"),
                    new ToolCall("two", "send", "{}")));
            var model = ScriptedChatModel.of(batch, ModelResponse.text("done"));
            var spec = parent(model).tools(sender(sends)).build();
            try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(item -> {
                if (item.position() == 2) {
                    return CompletableFuture.completedFuture(item.approve());
                }
                var failure = new InterruptedException("private dependency");
                return switch (source) {
                    case "request" -> raise(failure);
                    case "register" -> new CompletableFuture<ApprovalDecision>() {
                        @Override
                        public <U> CompletableFuture<U> handle(
                                java.util.function.BiFunction<? super ApprovalDecision, Throwable, ? extends U> callback) {
                            return raise(failure);
                        }
                    };
                    default -> CompletableFuture.failedFuture(failure);
                };
            }).build()) {
                var result = awaitResult(app.start(spec, request().build(), ignored -> {}));
                assertEquals(RunStatus.COMPLETED, result.status(), source);
                assertEquals(List.of(new ToolAction("one", new ToolResult.Denied(TOOL_AUTH_ERROR)),
                        new ToolAction("two", new ToolResult.Success("sent"))), result.steps().getFirst().toolResults());
                assertEquals(1, sends.get());
                model.assertExhausted();
            }
        }
    }

    @Test
    void interruptingTheActualWaitCancelsAndPreservesTheInterruptFlag() throws Exception {
        var inbox = new Inbox();
        var sends = new AtomicInteger();
        var driver = new CompletableFuture<Thread>();
        var interrupted = new AtomicBoolean();
        var spec = parent(ScriptedChatModel.of(SEND)).tools(sender(sends)).build();
        try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(item -> {
            driver.complete(Thread.currentThread());
            return inbox.request(item);
        }).build()) {
            var handle = app.start(spec, request().build(), e -> {
                if (e instanceof RunEvent.Terminal) {
                    interrupted.set(Thread.currentThread().isInterrupted());
                }
            });
            try {
                var item = inbox.take();
                var thread = driver.get(5, TimeUnit.SECONDS);
                awaitTimedWait(thread);
                thread.interrupt();
                assertEquals(RunStatus.CANCELLED, awaitResult(handle, inbox).status());
                assertTrue(interrupted.get());
                assertTrue(inbox.answer.complete(item.approve()));
                assertEquals(0, sends.get());
            } finally {
                handle.cancel();
            }
        }
    }

    @Test
    @SuppressWarnings({"rawtypes", "unchecked"})
    void anUntypedAdapterCannotStrandTheGateWithAnUnexpectedValue() {
        var terminal = new CountDownLatch(1);
        var sends = new AtomicInteger();
        var spec = parent(ScriptedChatModel.of(SEND, ModelResponse.text("done"))).tools(sender(sends)).build();
        CompletableFuture raw = CompletableFuture.completedFuture("private");
        try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(item -> raw).build()) {
            var handle = app.start(spec, request().build(), event -> {
                if (event instanceof RunEvent.Terminal) {
                    terminal.countDown();
                }
            });
            try {
                awaitLatch(terminal);
                var result = handle.await();
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(new ToolResult.Denied(TOOL_AUTH_ERROR),
                        result.steps().getFirst().toolResults().getFirst().result());
                assertEquals(0, sends.get());
            } finally {
                handle.cancel();
            }
        }
    }

    @Test
    void aRejectedCompletionCallbackDeniesOnlyTheAffectedRequest() throws Exception {
        for (boolean immediate : List.of(true, false)) {
            var submitted = new CompletableFuture<ApprovalRequest>();
            var registered = new CountDownLatch(1);
            var terminal = new CountDownLatch(1);
            var sends = new AtomicInteger();
            var channel = new CompletableFuture<ApprovalDecision>() {
                @Override
                public <U> CompletableFuture<U> handle(
                        java.util.function.BiFunction<? super ApprovalDecision, Throwable, ? extends U> callback) {
                    CompletableFuture<U> stage = super.handleAsync(callback, command -> {
                        throw new java.util.concurrent.RejectedExecutionException("private executor");
                    });
                    registered.countDown();
                    return stage;
                }
            };
            var batch = ModelResponse.tools(List.of(
                    new ToolCall("one", "send", "{}"), new ToolCall("two", "send", "{}")));
            var model = ScriptedChatModel.of(batch, ModelResponse.text("done"));
            var spec = parent(model).tools(sender(sends).withSideEffects()).build();
            try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(item -> {
                if (item.position() == 2) {
                    return CompletableFuture.completedStage(item.approve());
                }
                submitted.complete(item);
                if (immediate) {
                    channel.complete(item.approve());
                }
                return channel;
            }).build()) {
                var handle = app.start(spec, request().build(), e -> {
                    if (e instanceof RunEvent.Terminal) {
                        terminal.countDown();
                    }
                });
                try {
                    var item = submitted.get(5, TimeUnit.SECONDS);
                    awaitLatch(registered);
                    if (!immediate) {
                        channel.complete(item.approve());
                    }
                    awaitLatch(terminal);
                    var result = handle.await();
                    assertEquals(RunStatus.COMPLETED, result.status());
                    assertEquals(List.of(new ToolAction("one", new ToolResult.Denied(TOOL_AUTH_ERROR)),
                            new ToolAction("two", new ToolResult.Success("sent"))),
                            result.steps().getFirst().toolResults());
                    assertEquals(List.of(2), result.effects().stream().map(ToolEffect::position).toList());
                    assertEquals(1, sends.get());
                    model.assertExhausted();
                } finally {
                    handle.cancel();
                }
            }
        }
    }

    @Test
    void anExceptionWhoseMessageCannotBeReadCannotStrandAnApproval() {
        var registered = new CountDownLatch(1);
        var reply = new CompletableFuture<ApprovalDecision>() {
            @Override
            public <U> CompletableFuture<U> handle(
                    java.util.function.BiFunction<? super ApprovalDecision, Throwable, ? extends U> callback) {
                CompletableFuture<U> stage = super.handle(callback);
                registered.countDown();
                return stage;
            }
        };
        var sends = new AtomicInteger();
        var terminals = new AtomicInteger();
        var events = new CopyOnWriteArrayList<RunEvent>();
        var batch = ModelResponse.tools(List.of(
                new ToolCall("one", "send", "{}"), new ToolCall("two", "send", "{}")));
        var model = ScriptedChatModel.of(batch, ModelResponse.text("done"), ModelResponse.text("next"));
        var spec = parent(model).tools(sender(sends).withSideEffects()).build();
        try (var app = AgentRuntime.builder().authorization(a -> true).maxConcurrentAsyncRuns(1)
                .approvalHandler(item -> item.position() == 1 ? reply : CompletableFuture.completedStage(item.approve()))
                .build()) {
            var handle = app.start(spec, request().build(), event -> {
                events.add(event);
                if (event instanceof RunEvent.Terminal) {
                    terminals.incrementAndGet();
                }
            });
            try {
                awaitLatch(registered);
                assertTrue(reply.completeExceptionally(new RuntimeException() {
                    @Override
                    public String getLocalizedMessage() {
                        throw new IllegalStateException("unreadable cause");
                    }
                }));
                var result = awaitResult(handle);
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(List.of(new ToolAction("one", new ToolResult.Denied(TOOL_AUTH_ERROR)),
                        new ToolAction("two", new ToolResult.Success("sent"))), result.steps().getFirst().toolResults());
                assertEquals(List.of(2), result.effects().stream().map(ToolEffect::position).toList());
                assertEquals(1, sends.get());
                assertEquals(1, terminals.get());
                assertFalse(events.toString().contains("unreadable cause"));
                assertEquals("next", awaitResult(app.start(spec, request().build(), ignored -> {})).output());
                model.assertExhausted();
            } finally {
                handle.cancel();
                reply.complete(null);
            }
        }
    }

    @Test
    void theRunNeverWaitsOnAHostProvidedFutureImplementation() throws Exception {
        var reads = new AtomicInteger();
        class Channel<T> extends CompletableFuture<T> {
            @Override
            public <U> CompletableFuture<U> newIncompleteFuture() {
                return new Channel<>();
            }

            @Override
            public T get(long timeout, TimeUnit unit) throws InterruptedException {
                reads.incrementAndGet();
                throw new InterruptedException("private dependency");
            }
        }
        for (boolean cancel : List.of(false, true)) {
            var sends = new AtomicInteger();
            var calls = new AtomicInteger();
            var driver = new CompletableFuture<Thread>();
            var ready = new CompletableFuture<ApprovalRequest>();
            var answer = new Channel<ApprovalDecision>();
            var batch = ModelResponse.tools(List.of(
                    new ToolCall("one", "send", "{}"), new ToolCall("two", "send", "{}")));
            var spec = parent(ScriptedChatModel.of(batch, ModelResponse.text("done")))
                    .tools(sender(sends).withSideEffects()).build();
            try (var app = AgentRuntime.builder().authorization(a -> true).approvalHandler(item -> {
                calls.incrementAndGet();
                if (item.position() == 1) {
                    driver.complete(Thread.currentThread());
                    ready.complete(item);
                    if (!cancel) {
                        answer.completeExceptionally(new InterruptedException("channel failure"));
                    }
                    return answer;
                }
                return CompletableFuture.completedStage(item.approve());
            }).build()) {
                var handle = app.start(spec, request().build(), ignored -> {});
                try {
                    var item = ready.get(5, TimeUnit.SECONDS);
                    if (cancel) {
                        awaitTimedWait(driver.get(5, TimeUnit.SECONDS));
                        assertTrue(handle.cancel());
                    }
                    var result = awaitResult(handle);
                    assertEquals(cancel ? RunStatus.CANCELLED : RunStatus.COMPLETED, result.status());
                    assertEquals(cancel ? 1 : 2, calls.get());
                    assertEquals(cancel ? 0 : 1, sends.get());
                    if (cancel) {
                        assertTrue(answer.complete(item.approve()));
                        assertTrue(result.effects().isEmpty());
                    } else {
                        assertEquals(List.of(new ToolAction("one", new ToolResult.Denied(TOOL_AUTH_ERROR)),
                                new ToolAction("two", new ToolResult.Success("sent"))),
                                result.steps().getFirst().toolResults());
                        assertEquals(List.of(2), result.effects().stream().map(ToolEffect::position).toList());
                    }
                    assertEquals(0, reads.get());
                } finally {
                    handle.cancel();
                    answer.complete(null);
                }
            }
        }
    }

    @Test
    void failureOfTheDependentStageDoesNotConsultItsDiagnosticText() throws Exception {
        var registered = new CompletableFuture<CompletableFuture<?>>();
        var worker = new CompletableFuture<Thread>();
        var reply = new CompletableFuture<ApprovalDecision>() {
            @Override
            public <U> CompletableFuture<U> handle(
                    java.util.function.BiFunction<? super ApprovalDecision, Throwable, ? extends U> callback) {
                CompletableFuture<U> stage = super.handle(callback);
                worker.complete(Thread.currentThread());
                registered.complete(stage);
                return stage;
            }
        };
        var sends = new AtomicInteger();
        var batch = ModelResponse.tools(List.of(
                new ToolCall("one", "send", "{}"), new ToolCall("two", "send", "{}")));
        var model = ScriptedChatModel.of(batch, ModelResponse.text("done"));
        var spec = parent(model).tools(sender(sends).withSideEffects()).build();
        var reads = new AtomicInteger();
        try (var app = AgentRuntime.builder().authorization(a -> true)
                .approvalHandler(item -> item.position() == 1 ? reply : CompletableFuture.completedStage(item.approve()))
                .build()) {
            var handle = app.start(spec, request().build(), ignored -> {});
            try {
                var stage = registered.get(5, TimeUnit.SECONDS);
                awaitTimedWait(worker.get(5, TimeUnit.SECONDS));
                assertTrue(stage.completeExceptionally(new RuntimeException() {
                    @Override
                    public String toString() {
                        reads.incrementAndGet();
                        throw new IllegalStateException("unreadable cause");
                    }
                }));
                var result = awaitResult(handle);
                assertEquals(0, reads.get());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(List.of(new ToolAction("one", new ToolResult.Denied(TOOL_AUTH_ERROR)),
                        new ToolAction("two", new ToolResult.Success("sent"))), result.steps().getFirst().toolResults());
                assertEquals(List.of(2), result.effects().stream().map(ToolEffect::position).toList());
                assertEquals(1, sends.get());
                model.assertExhausted();
            } finally {
                handle.cancel();
                reply.complete(null);
            }
        }
    }
}
