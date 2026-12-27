package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.*;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;

import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;

import static io.github.nondirectional.nonchain.agent.DelegationCatalog.DELEGATE;
import static io.github.nondirectional.nonchain.agent.DelegationCatalog.GET_RESULT;
import static io.github.nondirectional.nonchain.agent.RunEvent.CompactionOutcome.*;
import static io.github.nondirectional.nonchain.agent.ToolResult.DenialCode.TOOL_DENIED;
import static io.github.nondirectional.nonchain.examples.PersonalHost.*;
import static org.junit.jupiter.api.Assertions.*;

@Timeout(60)
class PersonalAgentControlsTest {
    private enum Summary { OK, THREW, OVER_BUDGET }

    @Test
    void twoCompressionsPreserveConstraintsAndNeverRepeatAReadOrSendAnOversizedRequest() {
        for (var mode : MODES) {
            for (var summary : Summary.values()) compare(new PersonalHost(mode), summary);
        }
    }

    @Test
    void revokedWhileQueuedSkipsTheChildModel() {
        for (var mode : MODES) queued(new PersonalHost(mode));
    }

    @Test
    void revocationDuringAReadKeepsCompletedContentOutOfTheParent() {
        for (var mode : MODES) delivery(new PersonalHost(mode));
    }

    @Test
    void duplicateApprovalExecutesTheActionExactlyOnce() throws Exception {
        for (var mode : MODES) approve(new PersonalHost(mode));
    }

    private static final String QUESTION = "secret-compare days only";
    private static final String FIRST = "secret-first 18 days, $900 " + "a".repeat(5000);
    private static final String SECOND = "secret-second 21 days, $850 " + "b".repeat(5000);
    private static final String ONE = "secret-summary-18";
    private static final String BOTH = "secret-summary-18-and-21";
    private static final String OUTCOME = "secret-difference 3 days";
    private static final String DRAFT = "secret-draft";
    private static final int LIMIT = 8192 - 1024;
    record Document(String name) {}

    private static SessionKey key(PersonalHost host) {
        return new SessionKey(host.identity("alice"), "personal", "controls");
    }

    // Deterministic accounting for this fixture, including the simulated tool protocol overhead.
    private static long measure(ModelRequest request) {
        return body(request.messages()).length() + 2500L * request.tools().size();
    }

    private static void compare(PersonalHost host, Summary mode) {
        var key = key(host);
        var output = host.channels();
        var files = Map.of("first", FIRST, "second", SECOND);
        var reads = new ArrayList<String>();
        var read = Tool.define("read", "read a report", Document.class, String.class, (context, doc) -> {
            reads.add(doc.name());
            return files.get(doc.name());
        }).targets("name", "first", "second");
        var sent = new ArrayList<ModelRequest>();
        var summaries = new ArrayList<ModelRequest>();
        var checks = new ArrayList<Long>();
        var primary = host.model(request -> {
            sent.add(request);
            var content = body(request.messages());
            if (content.contains(BOTH)) return answer(OUTCOME);
            String name = content.contains(ONE) ? "second" : "first";
            return calls(new ToolCall(name, "read", "{\"name\":\"" + name + "\"}"));
        });
        var summary = model(false, request -> {
            summaries.add(request);
            if (summaries.size() == 1) return answer(ONE);
            if (mode == Summary.THREW) throw new IllegalStateException("secret-summary-failure");
            return answer(BOTH);
        });
        var budget = TokenBudget.reserveOutput(1024, (active, config, request, stream) -> {
            if (active == primary) {
                assertEquals(host.mode.stream(), stream);
                return measure(request);
            }
            assertSame(summary, active);
            assertFalse(stream);
            long tokens = mode == Summary.OVER_BUDGET && !checks.isEmpty() ? LIMIT + 1 : measure(request);
            checks.add(tokens);
            return tokens;
        });
        var spec = AgentSpec.builder().name(key.agentId()).model(primary).tools(read).build();
        var input = output.request(key, QUESTION).modelCallBudget(5).build();
        try (var runtime = host.runtime().authorization(access -> access.toolName().equals("read")
                && access.target().filter(files::containsKey).isPresent()).tokenBudget(budget)
                .contextCompactor(ContextCompactor.incremental(summary).toolExcerpt(6000)).build()) {
            var result = runtime.run(spec, input);
            boolean success = mode == Summary.OK;
            var status = success ? RunStatus.COMPLETED : RunStatus.BUDGET_EXCEEDED;
            var total = switch (mode) {
                case OK -> units(5);
                case THREW -> Optional.<TokenUsage>empty();
                case OVER_BUDGET -> units(3);
            };
            output.verify(key, result, status, total);
            assertEquals(List.of("first", "second"), reads);
            assertEquals(success ? 3 : 2, sent.size());
            assertEquals(success ? OUTCOME : "", result.output());
            assertEquals(success ? List.of(true, false, true, false, true) : List.of(true, false, true, false),
                    result.estimates().stream().map(TokenEstimate::fits).toList());
            for (var request : sent) {
                assertTrue(request.privateContext());
                assertTrue(request.messages().contains(Message.user(QUESTION)));
                assertEquals(1, request.tools().size());
                assertTrue(measure(request) <= LIMIT);
            }
            assertTrue(body(sent.get(1).messages()).contains(ONE));
            if (success) assertTrue(body(sent.getLast().messages()).contains(BOTH));
            assertEquals(2, checks.size());
            assertEquals(mode == Summary.OVER_BUDGET, checks.getLast() > LIMIT);
            assertEquals(mode == Summary.OVER_BUDGET ? 1 : 2, summaries.size());
            for (var request : summaries) {
                assertTrue(request.privateContext());
                assertTrue(request.tools().isEmpty());
                assertTrue(measure(request) <= LIMIT);
            }
            assertTrue(body(summaries.getFirst().messages()).contains(FIRST));
            if (summaries.size() == 2) {
                var data = body(summaries.getLast().messages());
                assertTrue(data.contains(ONE) && data.contains(SECOND));
                assertFalse(data.contains(FIRST));
            }
            var reports = output.events.stream().filter(RunEvent.CompactionFinished.class::isInstance)
                    .map(RunEvent.CompactionFinished.class::cast).toList();
            assertEquals(List.of(2, 3), reports.stream().map(RunEvent.CompactionFinished::number).toList());
            assertEquals(APPLIED, reports.getFirst().outcome());
            assertEquals(units(1), reports.getFirst().summaryUsage());
            assertEquals(success ? APPLIED : SUMMARY_FAILED, reports.getLast().outcome());
            assertEquals(mode != Summary.OVER_BUDGET, reports.getLast().summaryCalled());
            assertEquals(success ? units(1) : Optional.empty(), reports.getLast().summaryUsage());
            var actual = host.reopen().sessions().load(key);
            if (success) {
                assertEquals(1, actual.version());
                var entries = actual.transcript().entries();
                assertEquals(6, entries.size());
                assertEquals(Message.user(QUESTION), entries.getFirst());
                assertEquals(Message.toolResult("first", FIRST), entries.get(2));
                assertEquals(Message.toolResult("second", SECOND), entries.get(4));
                assertEquals(Message.assistant(OUTCOME), entries.getLast());
                assertFalse(body(entries).contains(ONE));
            } else {
                assertEquals(Session.empty(key), actual);
            }
        }
    }

    private static ToolCall delegate(String name) {
        return new ToolCall(name, DELEGATE, """
                {"target":"%s","task":"secret-task","background":true}
                """.formatted(name));
    }

    private static List<RunEvent.ToolDenied> denied(PersonalHost.Channels output) {
        return output.events.stream().filter(RunEvent.ToolDenied.class::isInstance)
                .map(RunEvent.ToolDenied.class::cast).toList();
    }

    private static void queued(PersonalHost host) {
        var key = key(host);
        var output = host.channels();
        var allowed = new AtomicBoolean(true);
        var occupied = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var first = AgentSpec.builder().name("first").instructions("read").model(host.model(request -> {
            occupied.complete(null);
            release.orTimeout(10, TimeUnit.SECONDS).join();
            return answer("secret-valid");
        })).build();
        var attempts = new AtomicInteger();
        var next = AgentSpec.builder().name("next").instructions("draft").model(host.model(request -> {
            attempts.incrementAndGet();
            return answer(DRAFT);
        })).build();
        var inputs = new ArrayList<ModelRequest>();
        var parent = AgentSpec.builder().name(key.agentId()).delegates(first, next).model(host.model(request -> {
            inputs.add(request);
            if (inputs.size() == 1) return calls(delegate("first"), delegate("next"));
            if (inputs.size() == 2) {
                occupied.orTimeout(10, TimeUnit.SECONDS).join();
                assertEquals(2, output.progress.stream().filter(p -> p.event().isEmpty()).count());
                allowed.set(false);
                release.complete(null);
                return answer("waiting");
            }
            return answer("finished");
        })).build();
        try (var runtime = host.runtime().maxParallelChildren(1).authorization(access ->
                access.toolName().equals(DELEGATE) && (access.target().filter("first"::equals).isPresent()
                        || access.target().filter("next"::equals).isPresent()
                        && (access.childRunId().isEmpty() || allowed.get()))).build()) {
            var result = runtime.run(parent, output.request(key, "start").build());
            output.verify(key, result, RunStatus.COMPLETED, units(4));
            assertEquals("finished", result.output());
            assertEquals(2, result.children().size());
            assertEquals(RunStatus.COMPLETED, result.children().getFirst().status());
            var child = result.children().getLast();
            assertEquals(RunStatus.CANCELLED, child.status());
            assertEquals(0, attempts.get());
            assertEquals(0, child.modelCalls());
            assertTrue(child.usage().isEmpty());
            var link = child.link();
            assertEquals(new ChildLink(result.runId(), link.runId(), 1, 2, true), link);
            var progress = output.progress.stream().filter(p -> p.link().equals(link)).toList();
            assertEquals(List.of(new ChildProgress(link, Optional.empty()), new ChildProgress(link, Optional.of(
                    new RunEvent.Terminal(link.runId(), RunStatus.CANCELLED, 0)))), progress);
            assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 1, 2, TOOL_DENIED)), denied(output));
            var last = body(inputs.getLast().messages());
            assertTrue(last.contains("secret-valid") && last.contains("TOOL_DENIED"));
            assertFalse(last.contains(DRAFT));
            var owner = new SessionKey(key.identity(), "next", key.sessionId());
            host.verifyTrace(owner, link.runId(), RunStatus.CANCELLED, Optional.empty()).ifPresent(trace ->
                    assertEquals(0, trace.completedSteps()));
        } finally {
            release.complete(null);
        }
    }

    private static void delivery(PersonalHost host) {
        var key = key(host);
        var output = host.channels();
        var reader = new CompletableFuture<Thread>();
        var revoked = new AtomicBoolean();
        var after = new AtomicInteger();
        var child = AgentSpec.builder().name("writer").instructions("draft").model(host.model(request -> {
            var thread = reader.orTimeout(10, TimeUnit.SECONDS).join();
            // The explicit read must already be waiting for this writer when the writer finishes.
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(10);
            while (thread.getState() != Thread.State.TIMED_WAITING) {
                if (System.nanoTime() - end >= 0) throw new AssertionError("Expected a pending read");
                Thread.yield();
            }
            return answer(DRAFT);
        })).build();
        var inputs = new ArrayList<ModelRequest>();
        var parent = AgentSpec.builder().name(key.agentId()).delegates(child).model(host.model(request -> {
            inputs.add(request);
            if (inputs.size() == 1) return calls(delegate("writer"));
            if (inputs.size() == 2) {
                var id = request.messages().getLast().text();
                return calls(new ToolCall("read", GET_RESULT,
                        "{\"runId\":\"" + id + "\",\"waitForCompletion\":true}"));
            }
            return answer(inputs.size() == 3 ? "waiting" : "done");
        })).build();
        var input = output.request(key, "start").onEvent(event -> {
            output.events.add(event);
            if (event instanceof RunEvent.ToolStarted start && start.number() == 2) {
                reader.complete(Thread.currentThread());
            }
        }).onChildProgress(progress -> {
            output.progress.add(progress);
            if (progress.event().orElse(null) instanceof RunEvent.Terminal) revoked.set(true);
        }).build();
        try (var runtime = host.runtime().authorization(access -> access.target().filter("writer"::equals).isPresent()
                && (access.toolName().equals(GET_RESULT) || access.toolName().equals(DELEGATE)
                && (access.childRunId().isEmpty() || !revoked.get()))).afterToolCall((access, value) -> {
                    after.incrementAndGet();
                    return value;
                }).build()) {
            var result = runtime.run(parent, input);
            output.verify(key, result, RunStatus.COMPLETED, units(5));
            assertEquals("done", result.output());
            assertEquals(4, inputs.size());
            assertTrue(revoked.get());
            assertEquals(0, after.get());
            assertEquals(1, result.children().size());
            var writer = result.children().getFirst();
            assertEquals(RunStatus.COMPLETED, writer.status());
            assertEquals(1, writer.modelCalls());
            var owner = new SessionKey(key.identity(), "writer", key.sessionId());
            host.verifyTrace(owner, writer.link().runId(), writer.status(), units(1));
            assertEquals(List.of(new ToolAction("read", new ToolResult.Denied(TOOL_DENIED))),
                    result.steps().get(1).toolResults());
            assertEquals(List.of(new RunEvent.ToolDenied(result.runId(), 2, 1, TOOL_DENIED),
                    new RunEvent.ToolDenied(result.runId(), 1, 1, TOOL_DENIED)), denied(output));
            assertEquals(Message.toolResult("read", "TOOL_DENIED"), inputs.get(2).messages().getLast());
            assertTrue(inputs.getLast().messages().getLast().text().contains("TOOL_DENIED"));
            assertTrue(inputs.stream().noneMatch(request -> body(request.messages()).contains(DRAFT)));
            assertFalse((output.text.toString() + output.thinking).contains(DRAFT));
            var stored = host.reopen().sessions().load(key).transcript().entries();
            assertTrue(stored.contains(Message.toolResult("read", "TOOL_DENIED")));
            assertFalse(body(stored).contains(DRAFT));
        }
    }

    record Mail(String to, String body) {}
    record Pending(ApprovalRequest action, CompletableFuture<ApprovalDecision> reply) {}

    private static void approve(PersonalHost host) throws Exception {
        var key = key(host);
        var output = host.channels();
        var inbox = new LinkedBlockingQueue<Pending>();
        var sent = new CopyOnWriteArrayList<Mail>();
        var operations = new CopyOnWriteArrayList<String>();
        var tool = Tool.define("send", "send a message", Mail.class, String.class, (context, message) -> {
            operations.add(context.idempotencyKey().orElseThrow());
            sent.add(message);
            return "sent";
        }).withSideEffects().requiringApproval();
        var attempts = new AtomicInteger();
        var model = host.model(request -> {
            if (attempts.incrementAndGet() <= 2) {
                return calls(new ToolCall("same", "send", "{\"to\":\"team\",\"body\":\"" + DRAFT + "\"}"));
            }
            return answer("completed");
        });
        var spec = AgentSpec.builder().name(key.agentId()).model(model).tools(tool).build();
        var terminal = new CompletableFuture<Void>();
        try (var runtime = host.runtime().authorization(access -> access.toolName().equals("send"))
                .approvalHandler(action -> {
                    var item = new Pending(action, new CompletableFuture<>());
                    inbox.add(item);
                    return item.reply();
                }).build()) {
            var handle = runtime.start(spec, output.request(key, "send once").build(), event -> {
                if (event instanceof RunEvent.Terminal) terminal.complete(null);
            });
            try {
                var first = inbox.poll(10, TimeUnit.SECONDS);
                assertNotNull(first);
                assertEquals(RunStatus.WAITING_APPROVAL, handle.status());
                assertEquals(handle.runId(), first.action().runId());
                assertEquals(key, first.action().session());
                assertEquals(1, first.action().step());
                assertEquals(Map.of("to", "team", "body", DRAFT), first.action().arguments());
                assertTrue(sent.isEmpty());
                assertTrue(first.reply().complete(first.action().approve()));
                assertFalse(first.reply().complete(first.action().approve()));
                var replay = inbox.poll(10, TimeUnit.SECONDS);
                assertNotNull(replay);
                assertEquals(RunStatus.WAITING_APPROVAL, handle.status());
                assertEquals(2, replay.action().step());
                assertEquals(first.action().callId(), replay.action().callId());
                assertEquals(first.action().arguments(), replay.action().arguments());
                assertEquals(1, sent.size());
                assertTrue(replay.reply().complete(first.action().approve()));
                terminal.get(10, TimeUnit.SECONDS);
                var result = handle.await();
                output.verify(key, result, RunStatus.COMPLETED, units(3));
                assertEquals(handle.runId(), result.runId());
                assertEquals(List.of(new Mail("team", DRAFT)), sent);
                assertEquals(1, result.effects().size());
                var effect = result.effects().getFirst();
                assertEquals(ToolEffect.Status.RETURNED, effect.status());
                assertEquals(1, effect.step());
                assertEquals(List.of(effect.idempotencyKey()), operations);
                assertEquals(3, attempts.get());
                assertTrue(inbox.isEmpty());
                assertEquals(new ToolResult.Success("sent"), result.steps().getFirst().toolResults().getFirst().result());
                assertEquals(new ToolResult.Denied(ToolResult.DenialCode.TOOL_AUTH_ERROR),
                        result.steps().get(1).toolResults().getFirst().result());
                var saved = host.reopen().sessions().load(key);
                assertEquals(1, saved.version());
                assertEquals(List.of(Message.toolResult("same", "sent"), Message.toolResult("same", "TOOL_AUTH_ERROR")),
                        saved.transcript().entries().stream().filter(m -> m.role() == Message.Role.TOOL).toList());
            } finally {
                handle.cancel();
            }
        }
    }
}
