package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolArguments;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.model.ToolParameters;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class ToolArgumentsTest {
    private record Data(List<Integer> points, Map<String, String> config, String name, String note) {}
    private record Options(Optional<String> x) {}

    private static List<ToolAction> invoke(Tool<?, ?> tool, List<String> arguments, List<ToolAccess> attempts) {
        var calls = IntStream.range(0, arguments.size()).mapToObj(i ->
                new ToolCall("call-" + i, tool.schema().name(), arguments.get(i))).toList();
        var model = ScriptedChatModel.of(ModelResponse.tools(calls), ModelResponse.text("done"));
        var spec = AgentSpec.builder().name("test").model(model).tools(tool).build();
        var request = RunRequest.builder().identity(new RunIdentity("org", "alice")).sessionId("s").input("go").build();
        try (var runtime = AgentRuntime.builder().authorization(a -> true).onToolAttempt(attempts::add).build()) {
            var result = runtime.run(spec, request);
            assertEquals(RunStatus.COMPLETED, result.status());
            var actions = result.steps().getFirst().toolResults();
            var messages = model.calls().getLast().request().messages();
            assertEquals(actions.stream().map(ToolAction::asMessage).toList(),
                    messages.stream().filter(m -> m.role() == Message.Role.TOOL).toList());
            assertEquals(calls.stream().map(ToolCall::id).toList(), actions.stream().map(ToolAction::callId).toList());
            model.assertExhausted();
            return actions;
        }
    }

    @Test
    void arraysNestedObjectsAndEscapesReachTheSameTypedHandler() {
        var received = new ArrayList<Data>();
        var tool = Tool.define("inspect", "inspect", Data.class, String.class, (c, input) -> {
            received.add(input);
            return input.name() + "|" + input.note();
        });
        var actions = invoke(tool, List.of("""
                {"points":[12,34],"config":{"k":"v"},"name":"a,b","note":"say \\"hi\\""}
                """), new ArrayList<>());
        assertEquals(List.of(new Data(List.of(12, 34), Map.of("k", "v"), "a,b", "say \"hi\"")), received);
        assertEquals(new ToolResult.Success("a,b|say \"hi\""), actions.getFirst().result());
    }

    @Test
    void emptyInputAndNullOptionalHaveTheSameBoundValue() {
        var expected = new Options(Optional.empty());
        assertEquals(expected, ToolParameters.of(Options.class).bind(ToolArguments.parse(null)));
        var received = new ArrayList<Options>();
        var tool = Tool.define("options", "options", Options.class, String.class, (c, input) -> {
            received.add(input);
            return input.x().orElse("null") + "|" + input.x().isPresent();
        });
        var attempts = new ArrayList<ToolAccess>();
        var actions = invoke(tool, List.of("", "   ", "{}", "{\"x\":null}"), attempts);
        assertEquals(List.of(expected, expected, expected, expected), received);
        assertEquals(4, attempts.size());
        for (var action : actions) {
            assertEquals(new ToolResult.Success("null|false"), action.result());
        }
    }

    @Test
    void invalidArgumentsNeverReachAnAttemptOrHandlerAndDoNotBreakTheGroup() {
        var invalid = List.of("{\"bad", "[1,2]", "null", "7", "{} []", "{\"x\":1}", "{\"y\":true}",
                "{\"x\":null,\"x\":\"second\"}", "{\"x\":{}}");
        var inputs = new ArrayList<>(invalid);
        inputs.add("{\"x\":\"last\"}");
        var received = new ArrayList<Options>();
        var tool = Tool.define("options", "options", Options.class, String.class, (c, input) -> {
            received.add(input);
            return input.x().orElseThrow();
        });
        var attempts = new ArrayList<ToolAccess>();
        var actions = invoke(tool, inputs, attempts);
        assertEquals(List.of(new Options(Optional.of("last"))), received);
        assertEquals(List.of("call-" + invalid.size()), attempts.stream().map(a -> a.callId().orElseThrow()).toList());
        for (var invalidAction : actions.subList(0, invalid.size())) {
            assertEquals(new ToolResult.Failed(), invalidAction.result());
        }
        assertEquals(new ToolResult.Success("last"), actions.getLast().result());
    }
}
