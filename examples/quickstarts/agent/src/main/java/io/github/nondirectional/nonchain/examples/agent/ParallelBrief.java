package io.github.nondirectional.nonchain.examples.agent;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.*;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;

public final class ParallelBrief {
    private ParallelBrief() {}

    static final String INSTRUCTIONS = "先给建议，再列天气和路况。";
    record Empty() {}
    record Demo(RunResult result, List<ModelRequest> requests, List<Integer> completionOrder,
                int weatherReads, int trafficReads, int sent, int skillReads) {}

    static Demo run(boolean allowSkill) {
        var weatherReads = new AtomicInteger();
        var trafficReads = new AtomicInteger();
        var sent = new AtomicInteger();
        var skillReads = new AtomicInteger();
        var traffic = Tool.define("traffic", "查询路况", WeatherLoop.City.class, String.class, (context, city) -> {
            trafficReads.incrementAndGet();
            return "路况畅通";
        });
        var mail = Tool.define("sendMail", "发信", Empty.class, String.class, (context, input) -> {
            sent.incrementAndGet();
            return "已发送";
        }).withSideEffects();
        var brief = Skill.of("brief", "生成出行简报", () -> {
            skillReads.incrementAndGet();
            return INSTRUCTIONS;
        });
        var requests = new ArrayList<ModelRequest>();
        var model = new LocalModel(request -> {
            requests.add(request);
            if (requests.size() == 1) {
                return ModelResponse.tools(List.of(
                        new ToolCall("a", "weather", "{\"city\":\"杭州\"}"),
                        new ToolCall("b", "traffic", "{\"city\":\"杭州\"}"),
                        new ToolCall("c", "sendMail", "{}"),
                        new ToolCall("d", "brief", "{}")));
            }
            return ModelResponse.text(request.messages().contains(Message.system(INSTRUCTIONS))
                    ? "建议步行。杭州 22 ℃，路况畅通。" : "杭州 22 ℃，路况畅通。");
        });
        var assistant = AgentSpec.builder().name("travel").model(model)
                .tools(WeatherLoop.weather(weatherReads), traffic, mail).skills(brief).build();
        var order = new ArrayList<Integer>();
        var trafficDone = new CompletableFuture<Void>();
        var request = RunRequest.builder().identity(new RunIdentity("org", "alice"))
                .sessionId("trip").input("按简报格式给我杭州的出行建议").onEvent(event -> {
                    if (event instanceof RunEvent.ToolFinished done && done.position() <= 2) {
                        order.add(done.position());
                        if (done.position() == 2) trafficDone.complete(null);
                    }
                }).build();
        ToolAuthorization policy = access -> switch (access.toolName()) {
            case "weather", "traffic" -> true;
            case "brief" -> allowSkill;
            default -> false;
        };
        // Control only the demo's completion order. The runtime still pairs all four results.
        try (var runtime = AgentRuntime.builder().authorization(policy).maxParallelTools(2)
                .beforeToolCall(access -> {
                    if (access.toolName().equals("weather")) trafficDone.orTimeout(5, TimeUnit.SECONDS).join();
                    return true;
                }).build()) {
            var result = runtime.run(assistant, request);
            return new Demo(result, List.copyOf(requests), List.copyOf(order),
                    weatherReads.get(), trafficReads.get(), sent.get(), skillReads.get());
        }
    }

    public static void main(String[] args) {
        for (boolean allowed : List.of(true, false)) {
            var demo = run(allowed);
            var actions = demo.result().steps().getFirst().toolResults();
            System.out.println("查询完成顺序 " + demo.completionOrder() + "，回填顺序 "
                    + actions.stream().map(ToolAction::callId).toList() + "，发信请求 " + actions.get(2).result()
                    + "，简报读取 " + demo.skillReads() + " 次");
            System.out.println(demo.result().output());
        }
    }
}
