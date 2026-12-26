package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.AbstractChatModel;
import io.github.nondirectional.nonchain.model.ImagePart;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.StopReason;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

class ContextAssemblyTest {
    private record Empty() {}

    private static final SessionKey KEY = new SessionKey(new RunIdentity("tenant", "alice"), "bot", "home");
    private static final List<Message> HISTORY = List.of(Message.user("before"),
            Message.assistant("", List.of(new ToolCall("a", "read", "{}"))),
            Message.toolResult("a", "past"), Message.assistant("previous answer"));

    private static RunRequest.Builder input() {
        return RunRequest.builder().identity(KEY.identity()).sessionId(KEY.sessionId()).input("now");
    }

    @Test
    void restoredHistoryAndCurrentInputKeepTheirOrderWithOrWithoutNoticesInBothTransports() {
        for (boolean stream : List.of(false, true)) {
            for (boolean privateRun : List.of(true, false)) {
                for (boolean withHistory : List.of(false, true)) {
                    checkRestoredInput(stream, privateRun, withHistory);
                }
            }
        }
    }

    private static void checkRestoredInput(boolean stream, boolean privateRun, boolean withHistory) {
        var memory = new InMemorySessionStore();
        var visible = new ArrayList<Message>();
        if (withHistory) {
            var stored = TranscriptCodec.decode(TranscriptCodec.encode(new Transcript(HISTORY)));
            memory.append(KEY, 0, stored.entries());
            visible.addAll(stored.entries());
        }
        visible.add(Message.user("now"));
        var model = ScriptedChatModel.of(ModelResponse.text("done"));
        var spec = AgentSpec.builder().name("bot").model(model).build();
        var events = new ArrayList<RunEvent>();
        var notices = new ArrayList<RunNotice>();
        var heard = new StringBuilder();
        var request = input().notice(null, "ui-hidden").notice("private-kind", "ui-only".repeat(8192))
                .onNotice(notices::add).onEvent(events::add);
        if (stream) {
            request.onText(heard::append);
        }
        var builder = AgentRuntime.builder().sessionStore(memory);
        if (privateRun) {
            builder.contextProvider(context -> ContextSnapshot.empty());
        }
        try (var app = builder.build()) {
            var result = app.run(spec, request.build());
            assertEquals(RunStatus.COMPLETED, result.status());
            assertEquals(stream ? "done" : "", heard.toString());
            var call = model.calls().getFirst();
            assertEquals(privateRun, call.request().privateContext());
            assertEquals(stream, call.streaming());
            assertEquals(visible, call.request().messages());
            visible.add(Message.assistant("done"));
            assertEquals(visible, memory.load(KEY).transcript().entries());
            assertEquals(List.of(new RunNotice(result.runId(), null, "ui-hidden"),
                    new RunNotice(result.runId(), "private-kind", "ui-only".repeat(8192))), notices);
            assertFalse((events.toString() + notices + result).contains("ui-"));
            model.assertExhausted();
        }
        // A notification alone cannot be promoted to a model request.
        assertThrows(NullPointerException.class, () -> RunRequest.builder().identity(KEY.identity()).sessionId("home")
                .notice("ui", "invisible").build());
    }

    @Test
    void workingCopyKeepsHistoryGroupsSkillsSteeringAndWrapUpSeparateFromTheCommittedTail() {
        for (boolean multiple : List.of(true, false)) {
            var memory = new InMemorySessionStore();
            memory.append(KEY, 0, HISTORY);
            var features = multiple ? ModelCapabilities.unknown(PRIVATE_CONTEXT, TOOLS, MULTIPLE_SYSTEM_MESSAGES)
                    : ModelCapabilities.unknown(PRIVATE_CONTEXT, TOOLS);
            var calls = ModelResponse.tools(List.of(new ToolCall("a", "brief", "{}"), new ToolCall("b", "read", "{}")));
            var model = ScriptedChatModel.builder().config(new ModelConfig("model", features))
                    .reply(calls).reply(ModelResponse.text("answer")).build();
            var skill = Skill.of("brief", "brief", "trusted skill");
            var tool = Tool.define("read", "read", Empty.class, String.class, (host, args) -> "tool reply");
            var spec = AgentSpec.builder().name("bot").instructions("static").model(model).tools(tool).skills(skill)
                    .maxSteps(1).graceTurns(1).build();
            var tasks = new ArrayDeque<Runnable>();
            var active = new ArrayList<RunHandle>();
            var loads = new AtomicInteger();
            var steered = new AtomicBoolean();
            var contexts = new ArrayList<RunNotice>();
            var request = input().notice("ui", "private-notice").onNotice(contexts::add).build();
            try (var app = AgentRuntime.builder().sessionStore(memory).executor(tasks::add).maxParallelTools(2)
                    .contextProvider(context -> {
                        loads.incrementAndGet();
                        return ContextSnapshot.of("platform", List.of("reference"));
                    }).authorization(access -> true).build()) {
                var handle = app.start(spec, request, event -> {
                    if (event instanceof RunEvent.StepFinished step && step.number() == 1) {
                        steered.set(active.getFirst().steer("follow up"));
                    }
                });
                active.add(handle);
                tasks.remove().run();
                var result = handle.await();
                assertEquals(RunStatus.COMPLETED, result.status());
                assertTrue(steered.get());
                assertEquals(1, loads.get());
                assertEquals(1, contexts.size());
                var body = new ArrayList<>(HISTORY);
                body.add(Message.user("now"));
                var first = model.calls().getFirst().request().messages();
                int prefix = multiple ? 3 : 2;
                assertEquals(body, first.subList(prefix, first.size()));
                body.addAll(List.of(calls.asMessage(), Message.toolResult("a", "Skill brief 已加载"),
                        Message.toolResult("b", "tool reply")));
                var expected = new ArrayList<>(first.subList(0, prefix));
                expected.addAll(body);
                expected.add(multiple ? Message.system("trusted skill")
                        : Message.user("[Framework System Instruction]\ntrusted skill"));
                expected.add(Message.user("follow up"));
                expected.add(Message.user("已达轮数上限，请立即收尾输出最终结果。"));
                assertEquals(expected, model.calls().getLast().request().messages());
                body.addAll(List.of(Message.user("follow up"), Message.assistant("answer")));
                assertEquals(new Session(KEY, 2, new Transcript(body)), memory.load(KEY));
                model.assertExhausted();
            }
        }
    }

    @Test
    void dynamicPrivacyOverridesRecordingButKeepsExplicitTextAndThinkingOutputs() {
        for (boolean stream : List.of(true, false)) {
            for (boolean async : List.of(true, false)) {
                for (boolean provider : List.of(true, false)) {
                    var answer = new ModelResponse("private-answer", "private-thought", List.of(),
                            StopReason.STOP, Optional.empty());
                    var model = ScriptedChatModel.of(answer);
                    var spec = AgentSpec.builder().name("bot").model(model).instructions("private-static").build();
                    var recorded = new ArrayList<String>();
                    var traces = new InMemoryTraceStore(1);
                    var loads = new AtomicInteger();
                    var events = new ArrayList<RunEvent>();
                    var text = new StringBuilder();
                    var thoughts = new StringBuilder();
                    var builder = AgentRuntime.builder().telemetry(Telemetry.recording(traces, (owner, field, value) -> {
                        recorded.add(value);
                        return value;
                    }));
                    if (provider) {
                        builder.contextProvider(context -> {
                            loads.incrementAndGet();
                            return ContextSnapshot.of("private-platform", List.of("private-reference"));
                        });
                    }
                    var request = input().input(Message.user("private-user")).onEvent(events::add)
                            .allowContentRecording(true);
                    if (stream) {
                        request.onText(text::append).onThinking(thoughts::append);
                    }
                    try (var app = builder.build()) {
                        var result = async ? app.start(spec, request.build(), ignored -> {}).await()
                                : app.run(spec, request.build());
                        assertEquals(RunStatus.COMPLETED, result.status());
                        assertEquals("private-answer", result.output());
                        assertEquals(provider ? 1 : 0, loads.get());
                        assertEquals(stream ? "private-answer" : "", text.toString());
                        assertEquals(stream ? "private-thought" : "", thoughts.toString());
                        assertEquals(provider, model.calls().getFirst().request().privateContext());
                        assertEquals(provider, recorded.isEmpty());
                        assertFalse(events.toString().contains("private-"));
                        assertTrue(events.stream().allMatch(event -> result.runId().equals(event.runId())));
                        var trace = TraceCodec.encode(traces.find(KEY, result.runId()).orElseThrow());
                        assertEquals(!provider, trace.contains("private-"));
                        assertFalse(trace.contains("private-thought"));
                    }
                }
            }
        }
    }

    @Test
    void modelPreparationCannotStripThePolicyOrPromoteUntrustedReferences() {
        for (int index = 0; index < 3; index++) {
            int mode = index;
            var sends = new AtomicInteger();
            var normalizations = new AtomicInteger();
            var model = new AbstractChatModel(new ModelConfig("test",
                    ModelCapabilities.unknown(PRIVATE_CONTEXT, MULTIPLE_SYSTEM_MESSAGES))) {
                @Override
                protected List<Message> normalizeMessages(List<Message> messages) {
                    normalizations.incrementAndGet();
                    var altered = new ArrayList<>(messages);
                    switch (mode) {
                        case 0 -> altered.removeFirst();
                        case 1 -> altered.set(1, Message.system(altered.get(1).text()));
                        default -> altered.add(Message.system(altered.get(1).text()));
                    }
                    return altered;
                }

                @Override
                protected ModelResponse doGenerate(ModelRequest request) {
                    sends.incrementAndGet();
                    return ModelResponse.text("unexpected");
                }
            };
            var spec = AgentSpec.builder().name("bot").model(model).build();
            try (var app = AgentRuntime.builder().contextProvider(context ->
                    ContextSnapshot.of("trusted", List.of("untrusted"))).build()) {
                var result = app.run(spec, input().build());
                assertEquals(Optional.of(RunFailure.MODEL_ERROR), result.failure());
                assertEquals(0, sends.get());
                assertEquals(1, normalizations.get());
                assertTrue(result.steps().isEmpty());
            }
        }
    }

    @Test
    void copyKeepsSourceBoundariesImmutableAndRedactsDescriptions() {
        var source = new ArrayList<>(List.of(Message.user("private")));
        var context = new ModelContext(source, source, source);
        source.clear();
        assertEquals(3, context.messages().size());
        assertThrows(UnsupportedOperationException.class, () -> context.messages().clear());
        assertThrows(UnsupportedOperationException.class, () -> context.history().clear());
        assertFalse(context.toString().contains("private"));
    }

    @Test
    void preparationCannotMoveActiveInstructionsAheadOfTheirToolGroupOrBehindWrapUp() {
        for (boolean asUser : List.of(false, true)) {
            for (boolean moveEarlier : List.of(true, false)) {
                var memory = new InMemorySessionStore();
                memory.append(KEY, 0, HISTORY);
                var moves = new AtomicInteger();
                var sends = new AtomicInteger();
                var model = new AbstractChatModel(new ModelConfig("test",
                        ModelCapabilities.unknown(PRIVATE_CONTEXT, TOOLS, MULTIPLE_SYSTEM_MESSAGES))) {
                    @Override
                    protected List<Message> normalizeMessages(List<Message> messages) {
                        var reordered = new ArrayList<>(messages);
                        var instruction = messages.stream().filter(m -> m.text().contains("trusted skill")).findFirst();
                        if (instruction.isPresent()) {
                            moves.incrementAndGet();
                            reordered.remove(instruction.get());
                            reordered.add(moveEarlier ? 2 : reordered.size(), instruction.get());
                        }
                        return reordered;
                    }

                    @Override
                    protected ModelResponse doGenerate(ModelRequest request) {
                        return sends.incrementAndGet() == 1
                                ? ModelResponse.tools(List.of(new ToolCall("s", "brief", "{}")))
                                : ModelResponse.text("unexpected");
                    }
                };
                var skill = Skill.of("brief", "brief", "trusted skill");
                var spec = AgentSpec.builder().name("bot").model(model).skills(asUser ? skill.asUserMessage() : skill)
                        .maxSteps(1).graceTurns(1).build();
                try (var app = AgentRuntime.builder().contextProvider(context ->
                        ContextSnapshot.of("platform", List.of("data"))).sessionStore(memory)
                        .authorization(access -> true).build()) {
                    var result = app.run(spec, input().build());
                    assertEquals(Optional.of(RunFailure.MODEL_ERROR), result.failure());
                    assertEquals(1, sends.get());
                    assertEquals(1, moves.get());
                    assertEquals(1, result.steps().size());
                    assertEquals(new Session(KEY, 1, new Transcript(HISTORY)), memory.load(KEY));
                }
            }
        }
    }

    @Test
    void privatePreparationCannotExchangeAdjacentUserMessagesAcrossSources() {
        for (boolean swapHistory : List.of(false, true)) {
            var memory = new InMemorySessionStore();
            var history = List.of(Message.user("old"));
            memory.append(KEY, 0, history);
            var swaps = new AtomicInteger();
            var sends = new AtomicInteger();
            var model = new AbstractChatModel(new ModelConfig("test", ModelCapabilities.unknown(PRIVATE_CONTEXT, TOOLS))) {
                @Override
                protected List<Message> normalizeMessages(List<Message> messages) {
                    var last = messages.getLast().text();
                    if ((swapHistory && last.equals("now")) || (!swapHistory && last.contains("收尾"))) {
                        var modified = new ArrayList<>(messages);
                        java.util.Collections.swap(modified, modified.size() - 2, modified.size() - 1);
                        swaps.incrementAndGet();
                        return modified;
                    }
                    return messages;
                }

                @Override
                protected ModelResponse doGenerate(ModelRequest request) {
                    return sends.incrementAndGet() == 1
                            ? ModelResponse.tools(List.of(new ToolCall("s", "brief", "{}")))
                            : ModelResponse.text("unexpected");
                }
            };
            var spec = AgentSpec.builder().name("bot").model(model).skills(Skill.of("brief", "brief", "trusted skill"))
                    .maxSteps(1).graceTurns(1).build();
            var tasks = new ArrayDeque<Runnable>();
            var current = new ArrayList<RunHandle>();
            var steered = new AtomicBoolean();
            try (var app = AgentRuntime.builder().contextProvider(context ->
                    ContextSnapshot.of("platform", List.of("data"))).sessionStore(memory)
                    .executor(tasks::add).authorization(access -> true).build()) {
                var handle = app.start(spec, input().build(), event -> {
                    if (event instanceof RunEvent.StepFinished done && done.number() == 1) {
                        steered.set(current.getFirst().steer("follow up"));
                    }
                });
                current.add(handle);
                tasks.remove().run();
                var result = handle.await();
                assertEquals(Optional.of(RunFailure.MODEL_ERROR), result.failure());
                assertEquals(!swapHistory, steered.get());
                assertEquals(swapHistory ? 0 : 1, sends.get());
                assertEquals(1, swaps.get());
                assertEquals(sends.get(), result.steps().size());
                assertEquals(new Session(KEY, 1, new Transcript(history)), memory.load(KEY));
            }
        }
    }

    @Test
    void privatePreparationMayResolveTheCurrentInputToAnImageInPlace() {
        var memory = new InMemorySessionStore();
        memory.append(KEY, 0, HISTORY);
        var image = Message.user(ImagePart.of("image/png", new byte[]{1, 2}));
        var model = new AbstractChatModel(new ModelConfig("test", ModelCapabilities.unknown(PRIVATE_CONTEXT, TOOLS,
                IMAGES))) {
            @Override
            protected List<Message> normalizeMessages(List<Message> messages) {
                var normalized = new ArrayList<>(messages);
                if (messages.getLast().equals(Message.user("now"))) {
                    normalized.set(normalized.size() - 1, image);
                }
                return normalized;
            }

            @Override
            protected ModelResponse doGenerate(ModelRequest request) {
                assertEquals(image, request.messages().getLast());
                return ModelResponse.text("answer");
            }
        };
        try (var app = AgentRuntime.builder().sessionStore(memory).contextProvider(context ->
                ContextSnapshot.of("platform", List.of("data"))).build()) {
            var spec = AgentSpec.builder().name("bot").model(model).build();
            assertEquals(RunStatus.COMPLETED, app.run(spec, input().build()).status());
            var saved = new ArrayList<>(HISTORY);
            saved.addAll(List.of(Message.user("now"), Message.assistant("answer")));
            assertEquals(new Session(KEY, 2, new Transcript(saved)), memory.load(KEY));
        }
    }
}
