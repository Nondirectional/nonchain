package io.github.nondirectional.nonchain.agent;

import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelCapabilities;
import io.github.nondirectional.nonchain.model.ModelConfig;
import io.github.nondirectional.nonchain.model.ModelDelta;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.ModelResponse;
import io.github.nondirectional.nonchain.model.ToolCall;
import io.github.nondirectional.nonchain.model.ToolSchema;
import io.github.nondirectional.nonchain.testkit.ScriptedChatModel;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(15)
class SkillActivationTest {
    private record Empty() {}

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(new RunIdentity("org", "alice")).sessionId("trip").input("go");
    }

    private static ToolCall call(String id, String name) {
        return new ToolCall(id, name, "{}");
    }

    private static AgentRuntime.Builder allowed() {
        return AgentRuntime.builder().authorization(access -> true);
    }

    @Test
    void injectsInTheSelectedRoleWithBothCapabilityDeclarationsRespected() {
        for (boolean explicitUser : List.of(false, true)) {
            for (boolean configured : List.of(false, true)) {
                for (boolean published : List.of(false, true)) {
                    var seen = new ArrayList<ModelRequest>();
                    var capable = ModelCapabilities.unknown(TOOLS, MULTIPLE_SYSTEM_MESSAGES);
                    var basic = ModelCapabilities.unknown(TOOLS);
                    var model = new ChatModel() {
                        @Override public ModelConfig config() {
                            return new ModelConfig("test", configured ? capable : basic);
                        }

                        @Override public ModelCapabilities capabilities() {
                            return published ? capable : basic;
                        }

                        @Override public ModelResponse generate(ModelRequest input) {
                            seen.add(input);
                            return seen.size() == 1 ? ModelResponse.tools(List.of(call("a", "brief")))
                                    : ModelResponse.text("done");
                        }

                        @Override public ModelResponse stream(ModelRequest input, Consumer<ModelDelta> listener) {
                            throw new AssertionError();
                        }
                    };
                    var skill = Skill.of("brief", "briefing", "instructions");
                    var spec = AgentSpec.builder().name("bot").model(model).instructions("system")
                            .skills(explicitUser ? skill.asUserMessage() : skill).build();
                    try (var app = allowed().build()) {
                        var result = app.run(spec, request().build());
                        assertEquals(RunStatus.COMPLETED, result.status());
                        assertEquals(2, seen.size());
                        assertEquals(List.of(Message.system("system"), Message.user("go")), seen.getFirst().messages());
                        var expected = explicitUser ? Message.user("[Skill: brief]\ninstructions")
                                : configured && published ? Message.system("instructions")
                                : Message.user("[Framework System Instruction]\ninstructions");
                        assertEquals(List.of(Message.system("system"), Message.user("go"),
                                result.steps().getFirst().response().asMessage(),
                                Message.toolResult("a", "Skill brief 已加载"), expected), seen.getLast().messages());
                    }
                }
            }
        }
    }

    @Test
    void parallelGroupCompletesBeforeInjectionWithOneDeniedCallAndNoOrdinarySkillCallbacks() {
        for (boolean streaming : List.of(false, true)) {
            var model = ScriptedChatModel.of(ModelResponse.tools(List.of(call("a", "weather"),
                    call("b", "traffic"), call("c", "sendMail"), call("d", "brief"))), ModelResponse.text("done"));
            var loaded = new CountDownLatch(1);
            var completed = new CopyOnWriteArrayList<String>();
            var weather = Tool.define("weather", "weather", Empty.class, String.class, (c, arg) -> {
                if (!loaded.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException();
                }
                completed.add("weather");
                return "sun";
            });
            var traffic = Tool.define("traffic", "traffic", Empty.class, String.class, (c, arg) -> {
                completed.add("traffic");
                return "clear";
            });
            var mail = Tool.define("sendMail", "send", Empty.class, String.class, (c, arg) -> {
                completed.add("mail");
                return "sent";
            });
            var brief = Skill.of("brief", "travel brief", () -> {
                completed.add("brief");
                loaded.countDown();
                return "private-instruction";
            });
            var spec = AgentSpec.builder().name("travel").model(model).tools(weather, traffic, mail).skills(brief).build();
            var events = new ArrayList<RunEvent>();
            var threads = new ArrayList<Thread>();
            var callbacks = new CopyOnWriteArrayList<String>();
            var active = new AtomicInteger();
            var max = new AtomicInteger();
            var input = request().onEvent(event -> {
                max.accumulateAndGet(active.incrementAndGet(), Math::max);
                events.add(event);
                threads.add(Thread.currentThread());
                active.decrementAndGet();
            });
            if (streaming) {
                input.onText(ignored -> {});
            }
            try (var app = allowed().maxParallelTools(2).authorization(a -> !"sendMail".equals(a.toolName()))
                    .onToolAttempt(a -> callbacks.add("attempt-" + a.toolName()))
                    .beforeToolCall(a -> callbacks.add("before-" + a.toolName()))
                    .afterToolCall((a, result) -> {
                        callbacks.add("after-" + a.toolName());
                        return result;
                    }).build()) {
                var result = app.run(spec, input.build());
                assertEquals(RunStatus.COMPLETED, result.status());
                assertEquals(List.of("traffic", "brief", "weather"), completed);
                assertEquals(List.of("weather", "traffic", "brief"), model.calls().getFirst().request().tools()
                        .stream().map(ToolSchema::name).toList());
                assertEquals(List.of("after-traffic", "after-weather", "attempt-traffic", "attempt-weather",
                        "before-traffic", "before-weather"), callbacks.stream().sorted().toList());
                var step = result.steps().getFirst();
                assertEquals(List.of(new ToolAction("a", new ToolResult.Success("sun")),
                        new ToolAction("b", new ToolResult.Success("clear")),
                        new ToolAction("c", new ToolResult.Denied(ToolResult.DenialCode.TOOL_NOT_AVAILABLE)),
                        new ToolAction("d", new ToolResult.Success("Skill brief 已加载"))), step.toolResults());
                assertEquals(List.of(Message.user("go"), step.response().asMessage(),
                        Message.toolResult("a", "sun"), Message.toolResult("b", "clear"),
                        Message.toolResult("c", "TOOL_NOT_AVAILABLE"), Message.toolResult("d", "Skill brief 已加载"),
                        Message.system("private-instruction")), model.calls().getLast().request().messages());
                assertTrue(model.calls().stream().allMatch(c -> c.streaming() == streaming));
                model.assertExhausted();
                var activation = new RunEvent.SkillActivated(result.runId(), 1, 4);
                assertEquals(List.of(activation), events.stream().filter(RunEvent.SkillActivated.class::isInstance).toList());
                assertEquals(2, events.stream().filter(RunEvent.ToolStarted.class::isInstance).count());
                assertEquals(2, events.stream().filter(RunEvent.ToolFinished.class::isInstance).count());
                assertEquals(1, events.stream().filter(RunEvent.ToolDenied.class::isInstance).count());
                assertTrue(events.subList(events.indexOf(activation), events.size()).stream()
                        .noneMatch(RunEvent.ToolFinished.class::isInstance));
                assertFalse(events.toString().contains("private-"));
                assertEquals(1, max.get());
                assertSame(Thread.currentThread(), threads.getFirst());
                assertSame(Thread.currentThread(), threads.getLast());
                assertTrue(threads.stream().anyMatch(Thread::isVirtual));
                assertTrue(threads.stream().anyMatch(t -> t != Thread.currentThread()));
            }
        }
    }

    @Test
    void outOfOrderSkillLoadsUseOriginalSlotsAndPersistOnlyWithinTheRunEvenWhenIdsRepeat() {
        var first = ModelResponse.tools(List.of(call("a", "one"), call("b", "two")));
        var second = ModelResponse.tools(List.of(call("a", "three")));
        var model = ScriptedChatModel.of(first, second, ModelResponse.text("done"), ModelResponse.text("new"));
        var loaded = new CountDownLatch(1);
        var reads = new AtomicInteger();
        var one = Skill.of("one", "description", () -> {
            try {
                if (!loaded.await(5, TimeUnit.SECONDS)) {
                    throw new IllegalStateException();
                }
            } catch (InterruptedException interrupted) {
                throw new IllegalStateException(interrupted);
            }
            reads.incrementAndGet();
            return "first";
        });
        var two = Skill.of("two", "description", () -> {
            reads.incrementAndGet();
            loaded.countDown();
            return "second";
        });
        var three = Skill.of("three", "description", () -> "third-" + reads.incrementAndGet());
        var spec = AgentSpec.builder().name("bot").model(model).skills(one, two, three).build();
        var events = new ArrayList<RunEvent>();
        try (var app = allowed().maxParallelTools(2).build()) {
            var handle = app.start(spec, request().build(), events::add);
            var result = handle.await();
            assertEquals("done", result.output());
            var next = List.of(Message.user("go"), first.asMessage(), Message.toolResult("a", "Skill one 已加载"),
                    Message.toolResult("b", "Skill two 已加载"), Message.system("first"), Message.system("second"));
            assertEquals(next, model.calls().get(1).request().messages());
            var last = new ArrayList<>(next);
            last.addAll(List.of(second.asMessage(), Message.toolResult("a", "Skill three 已加载"), Message.system("third-3")));
            assertEquals(last, model.calls().get(2).request().messages());
            var id = result.runId();
            assertEquals(List.of(new RunEvent.SkillActivated(id, 1, 1), new RunEvent.SkillActivated(id, 1, 2),
                            new RunEvent.SkillActivated(id, 2, 1)),
                    events.stream().filter(RunEvent.SkillActivated.class::isInstance).toList());
            var replay = new ArrayList<RunEvent>();
            handle.subscribe(replay::add).close();
            assertEquals(events, replay);
            assertEquals("new", app.run(spec, request().build()).output());
            assertEquals(List.of(Message.user("go")), model.calls().getLast().request().messages());
            assertEquals(3, reads.get());
            model.assertExhausted();
        }
    }

    @Test
    void instructionStaysBehindItsGroupAndAheadOfSteeringAndWrapUp() {
        var model = ScriptedChatModel.of(ModelResponse.tools(List.of(call("a", "brief"))), ModelResponse.text("done"));
        var spec = AgentSpec.builder().name("bot").model(model).maxSteps(1).graceTurns(1)
                .skills(Skill.of("brief", "description", "guidance")).build();
        var queued = new AtomicReference<Runnable>();
        var owner = new AtomicReference<RunHandle>();
        try (var app = allowed().executor(queued::set).build()) {
            owner.set(app.start(spec, request().build(), e -> {
                if (e instanceof RunEvent.SkillActivated) {
                    owner.get().steer("steering");
                }
            }));
            queued.get().run();
            assertEquals("done", owner.get().await().output());
            var messages = model.calls().getLast().request().messages();
            assertEquals(Message.toolResult("a", "Skill brief 已加载"), messages.get(2));
            assertEquals(Message.system("guidance"), messages.get(3));
            assertEquals(Message.user("steering"), messages.get(4));
            assertTrue(messages.getLast().text().contains("收尾"));
        }
    }

    @Test
    void aSingleInjectedSystemMessageStillRequiresBothCapabilitiesAfterPreparation() {
        for (boolean configured : List.of(false, true)) {
            for (boolean streaming : List.of(false, true)) {
                var full = ModelCapabilities.unknown(TOOLS, STREAMING, MULTIPLE_SYSTEM_MESSAGES);
                var reduced = ModelCapabilities.unknown(TOOLS, STREAMING);
                var model = new ChatModel() {
                    private int sent;
                    private boolean narrowed;

                    @Override public ModelConfig config() {
                        return new ModelConfig("fixture", configured && narrowed ? reduced : full);
                    }

                    @Override public ModelCapabilities capabilities() {
                        return !configured && narrowed ? reduced : full;
                    }

                    @Override public ModelRequest prepare(ModelRequest input) {
                        if (sent == 1 && input.messages().getLast().equals(Message.system("trusted"))) {
                            narrowed = true;
                        }
                        return input;
                    }

                    @Override public ModelResponse generate(ModelRequest input) {
                        return ++sent == 1 ? ModelResponse.tools(List.of(call("a", "brief")))
                                : ModelResponse.text("unexpected");
                    }

                    @Override public ModelResponse stream(ModelRequest input, Consumer<ModelDelta> listener) {
                        return generate(input);
                    }
                };
                var spec = AgentSpec.builder().name("bot").model(model)
                        .skills(Skill.of("brief", "description", "trusted")).build();
                var input = request();
                if (streaming) {
                    input.onText(ignored -> {});
                }
                try (var app = allowed().build()) {
                    var result = app.run(spec, input.build());
                    assertTrue(model.narrowed);
                    assertEquals(1, model.sent);
                    assertEquals(RunStatus.FAILED, result.status());
                    assertEquals(1, result.steps().size());
                }
            }
        }
    }
}
