package io.github.nondirectional.nonchain.testkit;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.model.ToolSchema;

import java.util.List;
import java.util.Objects;
import java.util.function.Function;

/** A test-side handler for synthetic model calls. It supplies no authorization or argument validation. */
public final class FakeTool {
    private final ToolSchema schema;
    private final Function<ToolCall, String> handler;
    private final EventRecorder<ToolCall> calls = new EventRecorder<>();

    public FakeTool(ToolSchema schema, Function<ToolCall, String> handler) {
        this.schema = Objects.requireNonNull(schema, "schema");
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    public ToolSchema schema() {
        return schema;
    }

    /** Matching invocations are recorded even when the handler throws. */
    public Message execute(ToolCall call) {
        if (!schema.name().equals(call.name())) {
            throw new AssertionError("Tool name does not match the configured schema");
        }
        calls.accept(call);
        return Message.toolResult(call.id(), handler.apply(call));
    }

    public List<ToolCall> calls() {
        return calls.snapshot();
    }

    public void assertCallCount(int expected) {
        calls.assertCount(expected);
    }
}
