package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolSchema;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static org.junit.jupiter.api.Assertions.*;

class SkillDiscoveryTest {
    private record Name(String name) {}

    private static AgentSpec.Builder builder(ScriptedChatModel model) {
        return AgentSpec.builder().name("bot").model(model);
    }

    private static RunRequest request() {
        return RunRequest.builder().identity(new RunIdentity("org", "user")).sessionId("one").input("go").build();
    }

    @Test
    void emptyAndDefaultDenyCatalogsHaveNoVisibleEntryPoint() {
        var model = ScriptedChatModel.of(ModelResponse.text("one"), ModelResponse.text("two"));
        var reads = new AtomicInteger();
        var definition = Skill.of("brief", "description", () -> String.valueOf(reads.incrementAndGet()));
        var spec = builder(model);
        try (var allow = AgentRuntime.builder().authorization(a -> true).build();
             var deny = AgentRuntime.builder().build()) {
            assertEquals("one", allow.run(spec.build(), request()).output());
            assertEquals("two", deny.run(spec.skills(definition).build(), request()).output());
            assertTrue(model.calls().stream().allMatch(c -> c.request().tools().isEmpty()));
            assertEquals(0, reads.get());
            model.assertExhausted();
        }
    }

    @Test
    void onlyAuthorizedDescriptionsAreVisibleInRegistrationOrderWithClosedEmptySchemas() {
        var model = ScriptedChatModel.of(ModelResponse.text("ok"));
        var reads = new AtomicInteger();
        var spec = builder(model).skills(
                Skill.of("format", "Format the response", () -> "private-" + reads.incrementAndGet()),
                Skill.of("restricted", "private-description", () -> "private-" + reads.incrementAndGet()),
                Skill.of("broken", "policy throws", () -> "private-" + reads.incrementAndGet()),
                Skill.of("brief", "Make a brief", () -> "private-" + reads.incrementAndGet())).build();
        try (var app = AgentRuntime.builder().authorization(access -> {
            if ("broken".equals(access.toolName())) {
                throw new IllegalStateException("private-policy");
            }
            return access.discovery() && access.arguments().isEmpty() && access.target().isEmpty()
                    && !"restricted".equals(access.toolName());
        }).build()) {
            assertEquals(RunStatus.COMPLETED, app.run(spec, request()).status());
            var tools = model.calls().getFirst().request().tools();
            assertEquals(List.of("format", "brief"), tools.stream().map(ToolSchema::name).toList());
            assertEquals(List.of("Format the response", "Make a brief"), tools.stream().map(ToolSchema::description).toList());
            for (var schema : tools) {
                var definition = schema.parameters().definition();
                assertEquals("object", definition.get("type"));
                assertEquals(Map.of(), definition.get("properties"));
                assertEquals(false, definition.get("additionalProperties"));
            }
            assertEquals(0, reads.get());
        }
    }

    @Test
    void rejectsToolAndDelegationConflictsInBothBuilderOrders() {
        var regular = Tool.define("read", "lookup", Name.class, String.class, (c, i) -> i.name());
        var delegate = Tool.define("delegate_to_subagent", "delegate", Name.class, String.class, (c, i) -> i.name())
                .targets("name", "research", "write");
        for (var name : List.of("read", "research", "write")) {
            var skill = Skill.of(name, "description", "body");
            var skillsFirst = assertThrows(IllegalStateException.class, () ->
                    builder(ScriptedChatModel.of()).skills(skill).tools(regular, delegate).build());
            var toolsFirst = assertThrows(IllegalStateException.class, () ->
                    builder(ScriptedChatModel.of()).tools(regular, delegate).skills(skill).build());
            assertTrue(skillsFirst.getMessage().contains(name));
            assertTrue(toolsFirst.getMessage().contains(name));
        }
        for (var reserved : List.of("delegate_to_subagent", "get_subagent_result", "steer_subagent")) {
            var error = assertThrows(IllegalStateException.class, () ->
                    builder(ScriptedChatModel.of()).skills(Skill.of(reserved, "description", "body")).build());
            assertTrue(error.getMessage().contains(reserved));
        }
        // Ordinary business values are not delegation names.
        var spec = builder(ScriptedChatModel.of()).tools(regular.targets("name", "brief"))
                .skills(Skill.of("brief", "description", "body")).build();
        assertEquals(List.of("brief"), spec.skills().names());
    }
}
