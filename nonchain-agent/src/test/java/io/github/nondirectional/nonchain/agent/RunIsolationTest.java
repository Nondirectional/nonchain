package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.TokenUsage;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;

import static org.junit.jupiter.api.Assertions.*;

class RunIsolationTest {
    private static final RunIdentity A = new RunIdentity("tenant-1", "user-1");
    private static final RunIdentity B = new RunIdentity("tenant-1", "user-2");

    @Test
    void twoUsersShareDefinitionRuntimeAndExternalSessionNameButNeverShareRunState() throws Exception {
        var results = overlap(Outcome.ANSWER);
        checkSuccess(results.alice(), "alpha", new TokenUsage(10, 1));
        checkSuccess(results.bob(), "beta", new TokenUsage(20, 2));
        assertNotSame(results.alice().steps(), results.bob().steps());
        assertNotSame(results.alice().steps().getFirst(), results.bob().steps().getFirst());
    }

    @Test
    void cancellingOneInFlightRequestDoesNotSignalTheOther() throws Exception {
        var results = overlap(Outcome.CANCEL);
        assertEquals(RunStatus.CANCELLED, results.alice().status());
        assertTrue(results.alice().failure().isEmpty());
        checkSuccess(results.bob(), "beta", new TokenUsage(20, 2));
    }

    @Test
    void oneProviderFailureCannotChangeTheOtherResult() throws Exception {
        var results = overlap(Outcome.FAIL);
        assertEquals(RunStatus.FAILED, results.alice().status());
        assertEquals(RunFailure.MODEL_ERROR, results.alice().failure().orElseThrow());
        assertTrue(results.alice().steps().isEmpty());
        assertFalse(results.alice().toString().contains("secret"));
        checkSuccess(results.bob(), "beta", new TokenUsage(20, 2));
    }

    private enum Outcome { ANSWER, CANCEL, FAIL }
    private record Results(RunResult alice, RunResult bob) {}

    private static Results overlap(Outcome outcome) throws Exception {
        var entered = new CountDownLatch(2);
        var release = new CountDownLatch(1);
        var cancelAlice = new AtomicBoolean();
        Function<ScriptedChatModel.Call, ModelResponse> handler = call -> {
            var request = call.request();
            entered.countDown();
            await(release);
            var question = request.messages().getLast().text();
            assertEquals(List.of(Message.system("shared instructions"), Message.user(question)), request.messages());
            assertTrue(request.tools().isEmpty());
            if (question.equals("first")) {
                assertTrue(request.privateContext());
                assertEquals(outcome == Outcome.CANCEL, request.cancellation().isCancelled());
                if (outcome == Outcome.FAIL) {
                    throw new IllegalStateException("secret-provider-message");
                }
                return ModelResponse.text("alpha").withUsage(new TokenUsage(10, 1));
            }
            assertEquals("second", question);
            assertFalse(request.privateContext());
            assertFalse(request.cancellation().isCancelled());
            return ModelResponse.text("beta").withUsage(new TokenUsage(20, 2));
        };
        var model = ScriptedChatModel.builder().respond(handler).respond(handler).build();
        var spec = AgentSpec.builder().name("personal").model(model).instructions("shared instructions").build();
        var runtime = AgentRuntime.builder().build();
        var alice = RunRequest.builder().identity(A).sessionId("home").input("first")
                .privateContext(true).cancellation(cancelAlice::get).build();
        var bob = RunRequest.builder().identity(B).sessionId("home").input("second").build();
        assertNotEquals(SessionKey.of(spec, alice), SessionKey.of(spec, bob));

        try (var threads = Executors.newVirtualThreadPerTaskExecutor()) {
            var a = threads.submit(() -> runtime.run(spec, alice));
            var b = threads.submit(() -> runtime.run(spec, bob));
            try {
                await(entered);
                assertFalse(a.isDone());
                assertFalse(b.isDone());
                if (outcome == Outcome.CANCEL) {
                    cancelAlice.set(true);
                }
            } finally {
                release.countDown();
            }
            var results = new Results(a.get(10, TimeUnit.SECONDS), b.get(10, TimeUnit.SECONDS));
            assertNotEquals(results.alice().runId(), results.bob().runId());
            model.assertExhausted();
            return results;
        }
    }

    private static void checkSuccess(RunResult result, String output, TokenUsage usage) {
        assertEquals(RunStatus.COMPLETED, result.status());
        assertEquals(output, result.output());
        assertEquals(usage, result.usage().orElseThrow());
        assertTrue(result.failure().isEmpty());
        assertEquals(1, result.steps().size());
        var step = result.steps().getFirst();
        assertEquals(1, step.number());
        assertEquals(output, step.response().text());
        assertEquals(result.usage(), step.response().usage());
    }

    private static void await(CountDownLatch signal) {
        try {
            assertTrue(signal.await(10, TimeUnit.SECONDS), "Both requests must execute concurrently");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError(interrupted);
        }
    }
}
