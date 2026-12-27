package io.github.nondirectional.nonchain.examples.agent;

import io.github.nondirectional.nonchain.agent.*;
import io.github.nondirectional.nonchain.model.*;

import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.concurrent.atomic.AtomicInteger;

public final class WeatherLoop {
    private WeatherLoop() {}

    record City(String city) {}
    record Weather(String city, double temperature) {}
    record Demo(RunResult result, List<ModelRequest> requests, int reads) {}

    static Tool<City, Weather> weather(AtomicInteger reads) {
        return Tool.define("weather", "查询城市天气", City.class, Weather.class, (context, input) -> {
            reads.incrementAndGet();
            return new Weather(input.city(), 22.0);
        });
    }

    static Demo run(boolean repeat) {
        var reads = new AtomicInteger();
        var requests = new ArrayList<ModelRequest>();
        var model = new LocalModel(request -> {
            requests.add(request);
            var last = request.messages().getLast();
            if (!repeat && last.role() == Message.Role.TOOL && last.text().contains("22.0")) {
                return ModelResponse.text("杭州现在 22 ℃");
            }
            var call = new ToolCall("w" + requests.size(), "weather", "{\"city\":\"杭州\"}");
            return new ModelResponse("正在查询", "", List.of(call), StopReason.TOOL_CALLS, Optional.empty());
        });
        var assistant = AgentSpec.builder().name("travel").model(model)
                .tools(weather(reads)).maxSteps(3).graceTurns(1).build();
        var request = RunRequest.builder().identity(new RunIdentity("org", "alice"))
                .sessionId("trip").input("杭州现在几度？").build();
        try (var runtime = AgentRuntime.builder().authorization(a -> a.toolName().equals("weather")).build()) {
            var result = runtime.run(assistant, request);
            return new Demo(result, List.copyOf(requests), reads.get());
        }
    }

    public static void main(String[] args) {
        for (boolean repeat : List.of(false, true)) {
            var result = run(repeat).result();
            System.out.println(result.status() + " " + result.steps().size() + " 步 " + result.output());
        }
    }
}
