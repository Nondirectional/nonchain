package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;

import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class ChildFixtures {
    static final RunIdentity OWNER = new RunIdentity("tenant", "operator");

    record Empty() {}

    static AgentSpec.Builder child(ChatModel model) {
        return target("writer", model);
    }

    static AgentSpec.Builder target(String name, ChatModel model) {
        return AgentSpec.builder().name(name).model(model).instructions("private instruction for " + name);
    }

    static AgentSpec.Builder parent(ChatModel model) {
        return AgentSpec.builder().name("office").model(model);
    }

    static RunRequest.Builder request() {
        return RunRequest.builder().identity(OWNER).sessionId("home").input("parent input");
    }

    static ToolCall task(String id, String name, String task, boolean background) {
        return new ToolCall(id, DelegationCatalog.DELEGATE, "{\"target\":\"" + name + "\",\"task\":"
                + StoredJson.write(task) + ",\"background\":" + background + "}");
    }

    static ToolCall query(String id, String runId, boolean wait) {
        var args = wait ? java.util.Map.of("runId", runId, "waitForCompletion", true) : java.util.Map.of("runId", runId);
        return new ToolCall(id, DelegationCatalog.GET_RESULT, StoredJson.write(args));
    }

    static ToolCall steer(String id, String runId, String message) {
        return new ToolCall(id, DelegationCatalog.STEER,
                StoredJson.write(java.util.Map.of("runId", runId, "message", message)));
    }

    static ModelResponse delegate(boolean background) {
        return ModelResponse.tools(List.of(task("delegate", "writer", "draft", background)));
    }

    static ModelResponse foreground() {
        return ModelResponse.tools(List.of(new ToolCall("delegate", DelegationCatalog.DELEGATE,
                "{\"target\":\"writer\",\"task\":\"draft\"}")));
    }

    static ModelResponse call(String id, String name) {
        return ModelResponse.tools(List.of(new ToolCall(id, name, "{}")));
    }

    static void awaitLatch(CountDownLatch latch) {
        try {
            if (!latch.await(5, TimeUnit.SECONDS)) {
                throw new AssertionError("Coordination timeout");
            }
        } catch (InterruptedException ex) {
            Thread.currentThread().interrupt();
            throw new AssertionError(ex);
        }
    }

    static void awaitTimedWait(Thread driver) {
        long limit = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
        while (driver.getState() != Thread.State.TIMED_WAITING) {
            if (limit - System.nanoTime() <= 0) {
                throw new AssertionError("Driver did not wait");
            }
            java.util.concurrent.locks.LockSupport.parkNanos(100_000);
        }
    }

    static void waitForCancellation(io.github.nondirectional.nonchain.core.CancellationToken signal) {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(6);
        while (!signal.isCancelled() && System.nanoTime() < deadline) {
            java.util.concurrent.locks.LockSupport.parkNanos(TimeUnit.MILLISECONDS.toNanos(1));
        }
        if (!signal.isCancelled()) {
            throw new AssertionError("Expected cancellation");
        }
    }

    private ChildFixtures() {}
}
