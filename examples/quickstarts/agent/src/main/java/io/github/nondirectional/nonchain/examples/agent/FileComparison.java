package io.github.nondirectional.nonchain.examples.agent;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Map;

public final class FileComparison {
    private FileComparison() {}

    static final String QUESTION = "依次读取甲、乙两份报告，只比较工期";
    static final String FIRST = "甲计划 30 天，成本 8 万。" + "甲".repeat(1800);
    static final String SECOND = "乙计划 40 天，成本 7 万。" + "乙".repeat(1800);
    static final String FIRST_SUMMARY = "甲工期为 30 天";
    private static final String BOTH = "甲工期为 30 天，乙为 40 天";
    enum Mode { NORMAL, FAILED_SUMMARY, OVERSIZED_SUMMARY }
    record File(String name) {}
    record Demo(RunResult result, List<String> reads, List<Long> sentTokens, List<Long> summaryChecks,
                List<String> summaries, Session session) {}

    // Fixed estimates for these complete requests, including the tool schema and protocol overhead.
    private static long estimate(ModelRequest request) {
        if (request.tools().size() != 1) throw new IllegalArgumentException("Expected a visible reader tool");
        if (request.messages().contains(Message.toolResult("甲", FIRST))) return 8100;
        if (request.messages().contains(Message.toolResult("乙", SECOND))) return 8400;
        if (contains(request, BOTH)) return 7168;
        if (contains(request, FIRST_SUMMARY)) return 4100;
        return 2000;
    }

    private static boolean contains(ModelRequest request, String text) {
        return request.messages().stream().anyMatch(m -> m.text().contains(text));
    }

    private static ModelResponse read(String name) {
        return ModelResponse.tools(List.of(new ToolCall(name, "readFile", "{\"name\":\"" + name + "\"}")));
    }

    static Demo run(Mode mode) {
        var files = Map.of("甲", FIRST, "乙", SECOND);
        var reads = new ArrayList<String>();
        var tool = Tool.define("readFile", "读取指定报告", File.class, String.class, (owner, input) -> {
            reads.add(input.name());
            return files.get(input.name());
        }).targets("name", "甲", "乙");
        var sent = new ArrayList<Long>();
        var model = new LocalModel(request -> {
            sent.add(estimate(request));
            if (!request.messages().contains(Message.user(QUESTION))) {
                throw new IllegalStateException("Missing original constraint");
            }
            if (contains(request, BOTH)) return ModelResponse.text("甲比乙少 10 天。");
            return read(contains(request, FIRST_SUMMARY) ? "乙" : "甲");
        });
        var summaries = new ArrayList<String>();
        var summarizer = new LocalModel(request -> {
            var payload = request.messages().getLast().text();
            summaries.add(payload);
            if (payload.contains(FIRST)) return ModelResponse.text(FIRST_SUMMARY);
            if (mode == Mode.FAILED_SUMMARY) throw new IllegalStateException("Summary unavailable");
            if (!payload.contains(FIRST_SUMMARY) || !payload.contains(SECOND)) {
                throw new IllegalStateException("Missing previous summary or new report");
            }
            return ModelResponse.text(BOTH);
        });
        var checks = new ArrayList<Long>();
        var budget = TokenBudget.reserveOutput(1024, (active, config, request, streaming) -> {
            if (active == model) return estimate(request);
            long tokens = mode == Mode.OVERSIZED_SUMMARY && !checks.isEmpty() ? 7169 : 7168;
            checks.add(tokens);
            return tokens;
        });
        var reader = AgentSpec.builder().name("reader").model(model).tools(tool).build();
        var sessions = new InMemorySessionStore();
        var request = RunRequest.builder().identity(new RunIdentity("org", "alice")).sessionId("files")
                .input(QUESTION).privateContext(true).modelCallBudget(5).build();
        try (var runtime = AgentRuntime.builder().sessionStore(sessions)
                .authorization(access -> access.toolName().equals("readFile")
                        && access.target().filter(files::containsKey).isPresent())
                .tokenBudget(budget).contextCompactor(ContextCompactor.incremental(summarizer)).build()) {
            var result = runtime.run(reader, request);
            return new Demo(result, reads, sent, checks, summaries, sessions.load(SessionKey.of(reader, request)));
        }
    }

    public static void main(String[] args) {
        for (Mode mode : Mode.values()) {
            var demo = run(mode);
            var estimates = demo.result().estimates().stream().map(TokenEstimate::inputTokens).toList();
            System.out.println(mode + " " + demo.result().status() + "，输入估算 " + estimates
                    + "，已发送 " + demo.sentTokens() + "，原始消息 " + demo.session().transcript().entries().size() + " 条");
            if (!demo.result().output().isEmpty()) System.out.println(demo.result().output());
        }
    }
}
