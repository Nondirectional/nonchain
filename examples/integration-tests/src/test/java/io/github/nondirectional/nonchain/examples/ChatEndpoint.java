package io.github.nondirectional.nonchain.examples;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;

/** Loopback only. Tests assert on the body actually received, including the streaming option. */
final class ChatEndpoint implements AutoCloseable {
    private final HttpServer server;
    private final ObjectMapper mapper = new ObjectMapper();
    private final List<JsonNode> requests = new CopyOnWriteArrayList<>();
    private final boolean reject;
    private final String answerJson;
    private final String toolJson;

    ChatEndpoint(boolean reject) throws IOException {
        this(reject, "answer");
    }

    ChatEndpoint(boolean reject, String answer) throws IOException {
        this(reject, answer, null);
    }

    static ChatEndpoint firstTool(String name) throws IOException {
        return new ChatEndpoint(false, "done", name);
    }

    private ChatEndpoint(boolean reject, String answer, String toolName) throws IOException {
        this.reject = reject;
        toolJson = toolName == null ? null : mapper.writeValueAsString(toolName);
        answerJson = mapper.writeValueAsString(answer);
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", this::handle);
        server.start();
    }

    String url() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    List<JsonNode> requests() {
        return List.copyOf(requests);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var request = mapper.readTree(exchange.getRequestBody());
            requests.add(request);
            boolean stream = request.path("stream").asBoolean();
            String content;
            if (reject) {
                content = "{\"error\":{\"message\":\"secret-error secret-reference secret-input\"}}";
            } else if (toolJson != null && requests.size() == 1) {
                var call = """
                        {"index":0,"id":"wire","type":"function","function":{"name":%s,"arguments":"{}"}}""".formatted(toolJson);
                content = stream ? """
                        data: {"choices":[{"index":0,"delta":{"tool_calls":[%s]},"finish_reason":"tool_calls"}]}

                        data: [DONE]

                        """.formatted(call) : """
                        {"choices":[{"index":0,"message":{"role":"assistant","tool_calls":[%s]},"finish_reason":"tool_calls"}]}
                        """.formatted(call);
            } else if (stream) {
                content = """
                        data: {"choices":[{"index":0,"delta":{"content":%s},"finish_reason":"stop"}]}

                        data: [DONE]

                        """.formatted(answerJson);
            } else {
                content = """
                        {"choices":[{"index":0,"message":{"role":"assistant","content":%s},"finish_reason":"stop"}]}
                        """.formatted(answerJson);
            }
            byte[] bytes = content.getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", stream && !reject ? "text/event-stream" : "application/json");
            exchange.sendResponseHeaders(reject ? 401 : 200, bytes.length);
            exchange.getResponseBody().write(bytes);
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
