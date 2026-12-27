package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.*;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.PersonalTestContext.*;
import static org.junit.jupiter.api.Assertions.*;

class PersonalPrivacyTest {
    private static final ResourceKey<Workspace> FILES = ResourceKey.of("secret-files", Workspace.class);
    private static final ResourceKey<LongTermMemory> MEMORY = ResourceKey.of("secret-memory", LongTermMemory.class);

    private static AgentSpec agent(ChatModel model) {
        return AgentSpec.builder().name(HOME.agentId()).model(model).build();
    }

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(ALICE).sessionId("home").input("secret-input");
    }

    @Test
    void selectionsAreValidatedFrozenAndLoadedInPriorityOrder() {
        assertThrows(IllegalStateException.class, () -> PersonalContext.builder().build());
        assertThrows(IllegalArgumentException.class, () -> PersonalContext.builder().workspace(FILES));
        assertThrows(IllegalArgumentException.class, () -> PersonalContext.builder().workspace(FILES, "a", "a"));
        assertThrows(IllegalArgumentException.class, () -> PersonalContext.builder().workspace(FILES, "../other"));
        assertThrows(IllegalArgumentException.class, () -> PersonalContext.builder().memory(MEMORY, "x", "x"));
        assertThrows(IllegalArgumentException.class, () -> PersonalContext.builder().memory(MEMORY, "a/b"));
        assertThrows(NullPointerException.class, () -> PersonalContext.builder().memory(null, "drink"));
        var filesOnly = PersonalContext.builder().workspace(FILES, "USER.md").build();
        assertThrows(IllegalStateException.class, filesOnly::rememberTool);
        assertThrows(IllegalStateException.class, filesOnly::forgetTool);
        var files = Workspace.inMemory((ctx, op, name) -> true);
        var memory = LongTermMemory.inMemory((ctx, op, name) -> true);
        var editor = editor(HOME);
        assertEquals(VersionedText.Update.APPLIED, files.write(editor, "USER.md", 0, "private notes"));
        assertEquals(VersionedText.Update.APPLIED, memory.remember(editor, "drink", 0, "tea"));
        String[] keys = {"drink", "food"};
        var builder = PersonalContext.builder().workspace(FILES, "SOUL.md", "USER.md").memory(MEMORY, keys);
        var personal = builder.build();
        keys[0] = "other";
        builder.memory(MEMORY, "other").workspace(FILES, "other");
        var spec = agent(ScriptedChatModel.of());
        var request = request().resource(FILES, files).resource(MEMORY, memory).build();
        var context = new RunContext(new Run(spec, request, Session.empty(HOME)));
        var snapshot = personal.load(context);
        assertEquals("", snapshot.platformInstructions());
        assertEquals(List.of("[Preference drink, version 1]\ntea", "[Preference food, version 0, unset]",
                "[Workspace USER.md]\nprivate notes"), snapshot.referenceData());
        assertTrue(personal.rememberTool().hasSideEffects());
        assertTrue(personal.forgetTool().hasSideEffects());
        assertFalse((context.toString() + snapshot + personal + personal.rememberTool()).contains("secret-"));
    }

    @Test
    void eitherBindingAloneClosesRecordingAndRawDiagnosticsEvenWithoutAPersonalProvider() {
        var files = Workspace.inMemory((ctx, op, name) -> true);
        var memory = LongTermMemory.inMemory((ctx, op, name) -> true);
        for (Object resource : List.of(files, memory)) {
            var input = request().resource(ResourceKey.of("opaque", Object.class), resource)
                    .allowContentRecording(true).privateContext(false).build();
            assertTrue(input.privateContext());
            assertFalse(input.allowContentRecording());
            var model = ScriptedChatModel.builder().reply(ModelResponse.text("secret-answer"))
                    .fail(() -> new IllegalStateException("secret-provider")).build();
            var traces = new InMemoryTraceStore(2);
            var observer = new AtomicInteger();
            try (var app = AgentRuntime.builder().telemetry(Telemetry.recording(traces, (key, field, text) -> {
                observer.incrementAndGet();
                return text;
            })).diagnostics((id, error) -> observer.incrementAndGet()).build()) {
                var first = app.run(agent(model), input);
                var second = app.run(agent(model), input);
                assertEquals(RunStatus.COMPLETED, first.status());
                assertEquals(RunStatus.FAILED, second.status());
                assertTrue(model.calls().stream().allMatch(call -> call.request().privateContext()));
                assertEquals(0, observer.get());
                for (var result : List.of(first, second)) {
                    assertFalse(TraceCodec.encode(traces.find(HOME, result.runId()).orElseThrow()).contains("secret-"));
                }
            }
        }
    }

    @Test
    void aForeignSnapshotMissingBindingOrUntrustedStoreFailureNeverReachesTheModelOrDiagnostics() {
        for (String mismatch : List.of("tenant", "user", "agent", "name", "missing", "null", "store", "denied")) {
            var observations = new AtomicInteger();
            var events = new ArrayList<RunEvent>();
            var model = ScriptedChatModel.of();
            var traces = new InMemoryTraceStore(1);
            var key = mismatch.equals("missing") ? ResourceKey.of("secret-memory", LongTermMemory.class) : MEMORY;
            var request = request().resource(key, new WrongMemory(mismatch)).onEvent(events::add).build();
            var personal = PersonalContext.builder().memory(MEMORY, "drink").build();
            try (var app = AgentRuntime.builder().contextProvider(personal)
                    .diagnostics((id, error) -> observations.incrementAndGet()).telemetry(Telemetry.metadata(traces)).build()) {
                var result = app.run(agent(model), request);
                assertEquals(Optional.of(RunFailure.CONTEXT_LOAD_ERROR), result.failure(), mismatch);
                assertEquals(0, model.callCount());
                assertEquals(0, observations.get());
                assertEquals(1, events.stream().filter(RunEvent.Terminal.class::isInstance).count());
                assertFalse((events.toString() + result + TraceCodec.encode(traces.find(HOME, result.runId())
                        .orElseThrow())).contains("secret-"));
            }
        }
    }

    private record WrongMemory(String mismatch) implements LongTermMemory {
        @Override public VersionedText recall(RunContext context, String key) {
            var identity = switch (mismatch) {
                case "tenant" -> new RunIdentity("foreign", "alice");
                case "user" -> new RunIdentity("tenant", "foreign");
                case "denied" -> throw new SecurityException("secret-denial");
                case "store" -> throw new AssertionError("secret-diagnostic");
                default -> ALICE;
            };
            if (mismatch.equals("null")) {
                return null;
            }
            return new VersionedText(identity, mismatch.equals("agent") ? "other" : HOME.agentId(),
                    mismatch.equals("name") ? "other" : key, 1,
                    Optional.of(new VersionedText.Content("secret-preference", "home", context.runId())));
        }

        @Override public VersionedText.Update remember(ToolContext ctx, String key, long expected, String text) {
            throw new AssertionError();
        }

        @Override public VersionedText.Update forget(ToolContext ctx, String key, long expected) {
            throw new AssertionError();
        }
    }

    @Test
    void cancellationInsideTheFinalStoreGrantCannotWrite() {
        var cancelled = new AtomicBoolean();
        var grants = new AtomicInteger();
        var memory = LongTermMemory.inMemory((ctx, op, key) -> {
            if (op == PersonalDataPolicy.Operation.REMEMBER && grants.incrementAndGet() == 2) {
                cancelled.set(true);
            }
            return true;
        });
        var personal = PersonalContext.builder().memory(MEMORY, "drink").build();
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(new ToolCall("same", "remember", """
                {"key":"drink","expectedVersion":0,"text":"tea"}
                """))));
        var spec = AgentSpec.builder().name(HOME.agentId()).model(model).tools(personal.rememberTool()).build();
        var events = new ArrayList<RunEvent>();
        try (var app = AgentRuntime.builder().authorization(access -> true).contextProvider(personal).build()) {
            var result = app.run(spec, request().resource(MEMORY, memory).cancellation(cancelled::get)
                    .onEvent(events::add).build());
            assertEquals(RunStatus.CANCELLED, result.status());
            assertEquals(2, grants.get());
            assertEquals(ToolEffect.Status.RETURNED, result.effects().getFirst().status());
            assertEquals(new ToolResult.Cancelled(), result.steps().getFirst().toolResults().getFirst().result());
            assertEquals(List.of(RunEvent.ToolOutcome.CANCELLED), events.stream()
                    .filter(RunEvent.ToolFinished.class::isInstance).map(RunEvent.ToolFinished.class::cast)
                    .map(RunEvent.ToolFinished::outcome).toList());
            assertFalse(events.stream().anyMatch(RunEvent.ToolDenied.class::isInstance));
            assertEquals(VersionedText.missing(editor(HOME), "drink"), memory.recall(editor(HOME), "drink"));
            model.assertExhausted();
        }
    }
}
