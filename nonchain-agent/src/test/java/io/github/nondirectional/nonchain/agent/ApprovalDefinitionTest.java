package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.ChildFixtures.*;
import static org.junit.jupiter.api.Assertions.*;

class ApprovalDefinitionTest {
    record Mail(String to, List<String> lines) {
        Mail {
            lines = lines.stream().map(String::strip).toList();
        }
    }

    @Test
    void sensitiveToolsPreserveTheirOtherFlagsAndCannotRunDirectly() {
        var calls = new AtomicInteger();
        class Service {
            @ToolDef(name = "send", description = "mail", sideEffects = true, approvalRequired = true,
                    targetField = "to", targets = {"alice", "bob"})
            public String send(ToolContext host, Mail input) {
                calls.incrementAndGet();
                return "sent";
            }
        }
        var service = new Service();
        var original = Tool.define("send", "mail", Mail.class, String.class, service::send);
        var restricted = original.targets("to", "alice", "bob");
        var spec = parent(ScriptedChatModel.of()).build();
        var input = request().build();
        var context = new ToolContext(new Run(spec, input, Session.empty(SessionKey.of(spec, input))));
        assertFalse(original.requiresApproval());
        assertFalse(restricted.withSideEffects().requiresApproval());
        assertFalse(original.requiringApproval().hasSideEffects());
        for (var tool : List.of(ToolCatalog.scan(service).find("send"),
                original.requiringApproval().withSideEffects().targets("to", "alice", "bob"),
                restricted.withSideEffects().requiringApproval())) {
            assertTrue(tool.requiresApproval());
            assertTrue(tool.hasSideEffects());
            assertSame(tool, tool.requiringApproval());
            assertEquals(restricted.schema(), tool.schema());
            assertEquals(List.of("alice", "bob"), tool.targets().names());
            assertThrows(IllegalStateException.class, () -> tool.invoke(context,
                    "{\"to\":\"alice\",\"lines\":[\"draft\"]}"));
        }
        assertEquals(0, calls.get());
    }

    @Test
    void decisionBelongsToOneRequestEvenWithTheSameCoordinatesAndArguments() {
        var spec = parent(ScriptedChatModel.of()).build();
        var input = request().build();
        var run = new Run(spec, input, Session.empty(SessionKey.of(spec, input)));
        var ctx = new ToolContext(run);
        var tool = Tool.define("send", "mail", Mail.class, String.class, (c, mail) -> "ok").requiringApproval();
        var parsed = tool.arguments("""
                {"to":"alice","lines":["  confidential  "],"userId":"forged"}
                """);
        var bound = tool.bind(parsed);
        var raw = new ToolAccess(ctx, "send", "alice", "same-id", parsed.values());
        var effective = new ToolAccess(ctx, "send", "alice", "same-id", bound.values());
        var first = new ApprovalRequest(1, 2, raw, effective);
        var second = new ApprovalRequest(1, 2, raw, effective);
        assertSame(first.approve(), first.approve());
        assertNotSame(first.approve(), second.approve());
        assertNotSame(first.reject(), second.reject());
        assertNotSame(first.reject(), first.approve());
        assertEquals(run.id, first.runId());
        assertEquals(SessionKey.of(spec, input), first.session());
        assertEquals(1, first.step());
        assertEquals(2, first.position());
        assertEquals("send", first.toolName());
        assertEquals("alice", first.target().orElseThrow());
        assertEquals("same-id", first.callId());
        assertTrue(first.origin().isEmpty());
        assertEquals(Map.of("to", "alice", "lines", List.of("  confidential  ")), first.rawArguments());
        assertEquals(Map.of("to", "alice", "lines", List.of("confidential")), first.arguments());
        for (var values : List.of(first.rawArguments(), first.arguments())) {
            assertThrows(UnsupportedOperationException.class, values::clear);
            assertThrows(UnsupportedOperationException.class, () -> ((List<?>) values.get("lines")).clear());
        }
        for (var view : List.of(first, first.approve(), first.reject())) {
            for (var marker : List.of("alice", "confidential", "same-id", "send")) {
                assertFalse(view.toString().contains(marker));
            }
        }
    }
}
