package io.github.nondirectional.nonchain.examples.agent;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static io.github.nondirectional.nonchain.agent.DelegationCatalog.DELEGATE;
import static io.github.nondirectional.nonchain.agent.DelegationCatalog.GET_RESULT;

public final class DraftApproval {
    private DraftApproval() {}

    static final String DRAFT = "本周按计划交付";
    static final String STEERING = "确认收件人是项目组";
    enum Mode {
        APPROVE, REJECT, REVOKE_SEND, REVOKE_DELIVERY, CANCEL_APPROVAL, CANCEL_WRITER,
        CHANGE_BODY, CHANGE_RECIPIENT;

        boolean revises() {
            return this == CHANGE_BODY || this == CHANGE_RECIPIENT;
        }
    }

    record Mail(String to, String body) {}
    record Query(String runId, boolean waitForCompletion) {}
    record Pending(ApprovalRequest request, CompletableFuture<ApprovalDecision> decision) {}
    record Demo(RunResult result, List<Mail> sent, List<ApprovalRequest> items, List<RunStatus> waiting,
                boolean duplicateAccepted, List<List<Message>> parentInputs, Message childReply) {}

    private static ToolCall background(String agent) {
        return new ToolCall(agent, DELEGATE, """
                {"target":"%s","task":"准备周报","background":true}
                """.formatted(agent));
    }

    private static ModelResponse send(String id, Mail mail) {
        return ModelResponse.tools(List.of(new ToolCall(id, "sendMail", ToolOutput.of(Mail.class).format(mail))));
    }

    private static LocalModel office(Mode mode, List<List<Message>> inputs) {
        return new LocalModel(request -> {
            var messages = request.messages();
            inputs.add(messages);
            var last = messages.getLast().text();
            if (inputs.size() == 1) return ModelResponse.tools(List.of(background("writer")));
            if (inputs.size() == 2) {
                var query = ToolOutput.of(Query.class).format(new Query(last, true));
                return ModelResponse.tools(List.of(new ToolCall("read", GET_RESULT, query)));
            }
            if (!messages.contains(Message.toolResult("read", DRAFT)) || !messages.contains(Message.user(STEERING))) {
                return ModelResponse.text("未收到可交付的草稿或补充要求");
            }
            if (inputs.size() == 3) return send("initial", new Mail("项目组", DRAFT));
            if (mode.revises() && inputs.size() <= 5) {
                var revised = new Mail(mode == Mode.CHANGE_RECIPIENT ? "组长" : "项目组",
                        mode == Mode.CHANGE_BODY ? "修订稿" : DRAFT);
                return send("revision", revised);
            }
            return ModelResponse.text("已发信".equals(last) ? "已发信" : "未发信");
        });
    }

    private static RunRequest.Builder request() {
        return RunRequest.builder().identity(new RunIdentity("org", "alice")).sessionId("mail")
                .input("后台委派 writer 起草周报，获批后发给项目组");
    }

    static Demo run(Mode mode) throws Exception {
        var sent = new ArrayList<Mail>();
        var mail = Tool.define("sendMail", "发信", Mail.class, String.class, (context, input) -> {
            sent.add(input);
            return "已发信";
        }).withSideEffects().requiringApproval();
        var writing = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var childReply = new AtomicReference<Message>();
        var writer = AgentSpec.builder().name("writer").instructions("只起草邮件").tools(mail)
                .model(new LocalModel(input -> {
                    var last = input.messages().getLast();
                    if (last.role() == Message.Role.TOOL) {
                        childReply.set(last);
                        return ModelResponse.text(DRAFT);
                    }
                    writing.complete(null);
                    release.orTimeout(10, TimeUnit.SECONDS).join();
                    input.throwIfCancelled();
                    // Even an attempted direct call from the writer must be refused.
                    return send("child", new Mail("项目组", DRAFT));
                })).build();
        var inputs = new ArrayList<List<Message>>();
        var parent = AgentSpec.builder().name("office").model(office(mode, inputs)).tools(mail)
                .delegations(Delegation.to(writer).authorization(a -> false).build()).build();
        var sendAllowed = new AtomicBoolean(true);
        var deliveryAllowed = new AtomicBoolean(true);
        ToolAuthorization policy = access -> switch (access.toolName()) {
            case DELEGATE, GET_RESULT -> access.target().filter("writer"::equals).isPresent()
                    && (access.childRunId().isEmpty() || deliveryAllowed.get());
            case "sendMail" -> access.context().origin().isEmpty() && sendAllowed.get();
            default -> false;
        };

        var inbox = new LinkedBlockingQueue<Pending>();
        var reading = new CompletableFuture<Void>();
        var done = new CompletableFuture<Void>();
        var input = request().onChildProgress(progress -> {
            if (mode == Mode.REVOKE_DELIVERY && progress.event().orElse(null) instanceof RunEvent.Terminal) {
                deliveryAllowed.set(false);
            }
        }).build();
        try (var runtime = AgentRuntime.builder().authorization(policy).approvalHandler(item -> {
            var pending = new Pending(item, new CompletableFuture<>());
            inbox.add(pending);
            return pending.decision();
        }).build()) {
            var handle = runtime.start(parent, input, event -> {
                if (event instanceof RunEvent.ToolStarted start && start.number() == 2) reading.complete(null);
                if (event instanceof RunEvent.Terminal) done.complete(null);
            });
            try {
                CompletableFuture.allOf(writing, reading).get(5, TimeUnit.SECONDS);
                if (!handle.steer(STEERING)) throw new IllegalStateException("Steering rejected");
                if (mode == Mode.CANCEL_WRITER) handle.cancel();
                release.complete(null);

                var items = new ArrayList<ApprovalRequest>();
                var waiting = new ArrayList<RunStatus>();
                boolean duplicateAccepted = false;
                if (mode != Mode.CANCEL_WRITER && mode != Mode.REVOKE_DELIVERY) {
                    int count = mode.revises() ? 3 : 1;
                    for (int i = 0; i < count; i++) {
                        var pending = inbox.poll(5, TimeUnit.SECONDS);
                        if (pending == null || !sent.isEmpty()) throw new IllegalStateException("Expected approval");
                        var item = pending.request();
                        items.add(item);
                        waiting.add(handle.status());
                        if (mode == Mode.REVOKE_SEND) sendAllowed.set(false);
                        if (mode == Mode.CANCEL_APPROVAL) handle.cancel();
                        // Reject the first draft, try its stale grant on a revision, then approve the revision itself.
                        if (mode == Mode.REJECT || mode.revises() && i == 0) {
                            pending.decision().complete(item.reject());
                        } else if (i == 1) {
                            pending.decision().complete(items.getFirst().approve());
                        } else {
                            pending.decision().complete(item.approve());
                            duplicateAccepted = pending.decision().complete(item.approve());
                        }
                    }
                }
                done.get(5, TimeUnit.SECONDS);
                return new Demo(handle.await(), List.copyOf(sent), items, waiting, duplicateAccepted, inputs, childReply.get());
            } finally {
                handle.cancel();
                release.complete(null);
            }
        }
    }

    record Queued(RunResult result, int writerCalls, int denials) {}

    static Queued revokeInQueue() {
        var occupied = new CompletableFuture<Void>();
        var release = new CompletableFuture<Void>();
        var allowed = new AtomicBoolean(true);
        var calls = new AtomicInteger();
        var denials = new AtomicInteger();
        var first = AgentSpec.builder().name("research").instructions("只整理资料").model(new LocalModel(input -> {
            occupied.complete(null);
            release.orTimeout(10, TimeUnit.SECONDS).join();
            return ModelResponse.text("资料齐全");
        })).build();
        var writer = AgentSpec.builder().name("writer").instructions("只起草邮件").model(new LocalModel(input -> {
            calls.incrementAndGet();
            return ModelResponse.text(DRAFT);
        })).build();
        var parent = AgentSpec.builder().name("office").delegates(first, writer).model(new LocalModel(input -> {
            if (input.messages().size() == 1) {
                return ModelResponse.tools(List.of(background("research"), background("writer")));
            }
            occupied.orTimeout(5, TimeUnit.SECONDS).join();
            allowed.set(false);
            release.complete(null);
            return ModelResponse.text("已停止起草");
        })).build();
        try (var runtime = AgentRuntime.builder().maxParallelChildren(1).authorization(access ->
                access.toolName().equals(DELEGATE) && (access.target().filter("research"::equals).isPresent()
                        || access.target().filter("writer"::equals).isPresent() && allowed.get())).build()) {
            var input = request().onEvent(event -> {
                if (event instanceof RunEvent.ToolDenied denied && denied.position() == 2) denials.incrementAndGet();
            }).build();
            return new Queued(runtime.run(parent, input), calls.get(), denials.get());
        } finally {
            release.complete(null);
        }
    }

    public static void main(String[] args) throws Exception {
        for (Mode mode : Mode.values()) {
            var demo = run(mode);
            System.out.println(mode + " " + demo.waiting() + " → " + demo.result().status()
                    + "，发信 " + demo.sent().size() + " 次");
        }
        System.out.println("排队撤权后子模型调用 " + revokeInQueue().writerCalls() + " 次");
    }
}
