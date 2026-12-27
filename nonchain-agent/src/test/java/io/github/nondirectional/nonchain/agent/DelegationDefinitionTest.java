package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static io.github.nondirectional.nonchain.agent.DelegationCatalog.DELEGATE;
import static org.junit.jupiter.api.Assertions.*;

class DelegationDefinitionTest {
    private final ScriptedChatModel model = ScriptedChatModel.of(ModelResponse.text("done"));
    private final AgentSpec writer = child(model).build();
    private final AgentSpec critic = target("critic", model).build();

    @Test
    void namesAndDescriptionsAreFrozenWithThePublishedTargets() {
        var options = Delegation.to(writer).description("public drafting");
        var targets = new Delegation[]{options.build(), Delegation.to(critic).build()};
        var builder = parent(model).delegations(targets);
        targets[0] = targets[1];
        options.description("replaced");
        var spec = builder.build();
        var catalog = spec.delegations();
        builder.delegates();
        assertEquals(List.of("writer", "critic"), catalog.names());
        assertTrue(catalog.contains("writer"));
        assertFalse(catalog.contains("absent"));
        assertFalse(catalog.contains(null));
        assertSame(writer, catalog.get("writer").agent());
        assertEquals("writer", catalog.get("writer").name());
        assertEquals("public drafting", catalog.get("writer").description());
        assertEquals("private instruction for writer", catalog.get("writer").agent().instructions());
        assertEquals("critic", catalog.get("critic").description());
        assertThrows(IllegalArgumentException.class, () -> catalog.get("absent"));
        assertThrows(UnsupportedOperationException.class, () -> catalog.names().clear());
        assertTrue(builder.build().delegations().names().isEmpty());
        assertTrue(spec.tools().schemas().isEmpty());
        assertNull(spec.tools().find(DELEGATE));
    }

    @Test
    void rejectsAmbiguousNamesMissingInstructionsAndNestedTargets() {
        for (var description : new String[]{" ", null}) {
            var failure = assertThrows(IllegalArgumentException.class,
                    () -> Delegation.to(writer).description(description).build());
            assertTrue(failure.getMessage().contains("description"));
        }
        var empty = AgentSpec.builder().name("empty").model(model).build();
        assertThrows(IllegalStateException.class, () -> Delegation.to(empty).build());
        assertThrows(IllegalStateException.class, () -> parent(model).delegates(writer, writer).build());
        assertThrows(IllegalStateException.class, () -> child(model).delegates(writer).build());
        var nested = target("nested", model).delegates(writer).build();
        assertThrows(IllegalStateException.class, () -> parent(model).delegates(nested).build());
        for (var name : DelegationCatalog.RESERVED) {
            assertThrows(IllegalStateException.class, () -> parent(model).delegates(target(name, model).build()).build());
            assertThrows(IllegalStateException.class, () -> parent(model).tools(tool(name)).delegates(writer).build());
            var misleading = child(model).tools(tool(name)).build();
            assertThrows(IllegalStateException.class, () -> parent(model).delegates(misleading).build());
        }
        assertThrows(IllegalStateException.class, () -> parent(model).tools(tool("writer")).delegates(writer).build());
        assertThrows(IllegalStateException.class, () -> parent(model).delegates(writer)
                .skills(Skill.of("writer", "desc", "body")).build());
        assertThrows(IllegalArgumentException.class, () -> Delegation.to(writer).modelCallBudget(-1));
    }

    @Test
    void modelSeesOnlyAuthorizedNamesAndPublicDescriptions() {
        var spec = parent(model).delegations(Delegation.to(critic).description("private-hidden-description").build(),
                Delegation.to(writer).description("public drafting").build()).build();
        var seen = new ArrayList<String>();
        try (var runtime = AgentRuntime.builder().authorization(access -> {
            if (access.discovery() && DELEGATE.equals(access.toolName())) {
                seen.add(access.target().orElseThrow());
                return access.target().orElseThrow().equals("writer");
            }
            return false;
        }).build()) {
            assertEquals(RunStatus.COMPLETED, runtime.run(spec, request().build()).status());
        }
        assertEquals(List.of("critic", "writer"), seen.stream().distinct().toList());
        var schemas = model.calls().getFirst().request().tools();
        assertEquals(1, schemas.size());
        var schema = schemas.getFirst();
        assertEquals(DELEGATE, schema.name());
        var parameters = schema.parameters().definition();
        var fields = (Map<?, ?>) parameters.get("properties");
        assertEquals(List.of("writer"), ((Map<?, ?>) fields.get("target")).get("enum"));
        assertEquals(List.of("target", "task"), parameters.get("required"));
        assertTrue(fields.containsKey("background"));
        assertTrue(schema.description().contains("public drafting"));
        for (var forbidden : List.of("private", "critic", "instruction")) {
            assertFalse((parameters + schema.description()).contains(forbidden));
        }
        model.assertExhausted();
    }

    @Test
    void absentOrFullyDeniedCatalogProducesNoSchema() {
        var parentModel = ScriptedChatModel.of(ModelResponse.text("1"), ModelResponse.text("2"));
        try (var runtime = AgentRuntime.builder().build()) {
            for (var spec : List.of(parent(parentModel).build(), parent(parentModel).delegates(writer).build())) {
                assertEquals(RunStatus.COMPLETED, runtime.run(spec, request().build()).status());
            }
        }
        assertTrue(parentModel.calls().stream().allMatch(call -> call.request().tools().isEmpty()));
        parentModel.assertExhausted();
    }

    @Test
    @org.junit.jupiter.api.Timeout(15)
    void rebuildingAChildDuringDispatchCannotChangeItsPublishedToolsOrStartANestedRun() throws Exception {
        for (boolean background : List.of(false, true)) {
            var original = new CountDownLatch(1);
            var ready = new CountDownLatch(1);
            var ordinary = new AtomicInteger();
            var outer = ScriptedChatModel.of(delegate(background), ModelResponse.text("pending"), ModelResponse.text("done"));
            var kid = ScriptedChatModel.builder().respond(call -> {
                original.countDown();
                try {
                    if (!ready.await(5, TimeUnit.SECONDS)) {
                        throw new AssertionError("Rebuild was not released");
                    }
                } catch (InterruptedException ex) {
                    throw new AssertionError(ex);
                }
                return ModelResponse.tools(List.of(task("one", "helper", "nested", true),
                        new io.github.nondirectional.nonchain.model.ToolCall("local", "read", "{}"),
                        new io.github.nondirectional.nonchain.model.ToolCall("two", "helper", "{}")));
            }).reply(ModelResponse.text("child reply")).build();
            var helper = ScriptedChatModel.of();
            var read = Tool.define("read", "read", Empty.class, String.class, (ctx, input) -> {
                ordinary.incrementAndGet();
                return "read result";
            });
            var builder = child(kid).tools(read);
            var spec = parent(outer).delegates(builder.build()).build();
            var submissions = new AtomicInteger();
            try (var app = AgentRuntime.builder().authorization(a -> true).maxParallelTools(3).build()) {
                var input = request().onChildProgress(event -> {
                    if (event.event().isEmpty()) {
                        submissions.incrementAndGet();
                    }
                }).build();
                var handle = app.start(spec, input, e -> {});
                try {
                    assertTrue(original.await(5, TimeUnit.SECONDS));
                    var changed = builder.delegates(target("helper", helper).build()).build();
                    assertThrows(IllegalStateException.class, () -> parent(outer).delegates(changed).build());
                } finally {
                    ready.countDown();
                }
                var result = handle.await();
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(1, submissions.get());
                assertEquals(1, result.children().size());
                assertEquals(RunStatus.COMPLETED, result.children().getFirst().status());
                assertEquals(1, ordinary.get());
                assertEquals(List.of(read.schema()), kid.calls().getFirst().request().tools());
                var inputs = kid.calls().getLast().request().messages();
                assertEquals(List.of("TOOL_NOT_AVAILABLE", "read result", "TOOL_NOT_AVAILABLE"),
                        inputs.subList(3, 6).stream().map(m -> m.text()).toList());
                assertTrue(outer.calls().getLast().request().messages().stream()
                        .anyMatch(m -> m.text().contains("child reply")));
            }
            helper.assertExhausted();
            kid.assertExhausted();
        }
    }

    private static Tool<Empty, String> tool(String name) {
        return Tool.define(name, "regular", Empty.class, String.class, (ctx, args) -> "result");
    }
}
