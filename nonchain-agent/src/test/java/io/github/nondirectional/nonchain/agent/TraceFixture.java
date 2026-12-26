package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.JsonSchema;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.TokenUsage;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.model.ToolSchema;

import java.util.List;
import java.util.Map;
import java.util.Optional;

final class TraceFixture {
    static final ToolSchema SCHEMA = new ToolSchema("lookup", "fixture", new JsonSchema(Map.of("type", "object")));
    static final ToolCall CALL = new ToolCall("sensitive-id", "lookup", "sensitive-arguments");
    static final ModelResponse MORE = new ModelResponse("", "sensitive-thinking", List.of(CALL),
            StopReason.TOOL_CALLS, Optional.of(new TokenUsage(8, 4)));
    static final ModelResponse DONE = new ModelResponse("sensitive-answer", "sensitive-thinking", List.of(),
            StopReason.STOP, Optional.of(new TokenUsage(9, 3)));

    private TraceFixture() {}

    static RunRequest.Builder input() {
        return RunRequest.builder().identity(new RunIdentity("sensitive-tenant", "sensitive-user"))
                .sessionId("sensitive-session").input("sensitive-input");
    }

    static AgentSpec spec(ChatModel model) {
        return AgentSpec.builder().name("sensitive-agent").instructions("sensitive-system").model(model)
                .maxSteps(2).graceTurns(0).build();
    }

    static Run run(ChatModel model, RunRequest request, Telemetry telemetry) {
        var spec = spec(model);
        return new Run(spec, request, Session.empty(SessionKey.of(spec, request)), false, telemetry);
    }

    static RunResult execute(Run run, ToolDispatcher dispatcher) {
        return new RunEngine(dispatcher, (id, failure) -> {}).execute(run);
    }

    static ToolDispatcher success() {
        return run -> new ToolDispatcher.Snapshot(List.of(SCHEMA), call -> new ToolResult.Success("sensitive-value"));
    }
}
