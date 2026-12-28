package io.github.nondirectional.nonchain.openai;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Real loopback transport with a finite queue. Never use production keys in these tests. */
final class LocalEndpoint implements AutoCloseable {
    record Request(String path, String authorization, JsonNode body) {}
    private record Reply(int status, String contentType, String body, Map<String, String> headers, HeldBody held) {
        Reply(int status, String contentType, String body, Map<String, String> headers) {
            this(status, contentType, body, headers, null);
        }
    }

    record HeldBody(CountDownLatch started, CountDownLatch release) implements AutoCloseable {
        @Override
        public void close() {
            release.countDown();
        }
    }

    private final ObjectMapper mapper = new ObjectMapper();
    private final HttpServer server;
    private final ConcurrentLinkedQueue<Reply> replies = new ConcurrentLinkedQueue<>();
    private final List<Request> requests = new CopyOnWriteArrayList<>();

    LocalEndpoint() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    String baseUrl() {
        return "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
    }

    void json(String body) {
        json(200, body);
    }

    void json(int status, String body) {
        json(status, body, Map.of());
    }

    void json(int status, String body, Map<String, String> headers) {
        replies.add(new Reply(status, "application/json", body, Map.copyOf(headers)));
    }

    void stream(String... chunks) {
        var body = new StringBuilder();
        for (String chunk : chunks) {
            body.append("data: ").append(chunk.strip()).append("\n\n");
        }
        replies.add(new Reply(200, "text/event-stream", body.append("data: [DONE]\n\n").toString(), Map.of()));
    }

    HeldBody holdBody(String body) {
        var held = new HeldBody(new CountDownLatch(1), new CountDownLatch(1));
        replies.add(new Reply(200, "application/json", body, Map.of(), held));
        return held;
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var body = mapper.readTree(exchange.getRequestBody());
            requests.add(new Request(exchange.getRequestURI().getPath(),
                    exchange.getRequestHeaders().getFirst("Authorization"), body));
            var reply = replies.poll();
            if (reply == null) {
                reply = new Reply(500, "application/json", "{\"error\":{\"message\":\"Unexpected request\"}}", Map.of());
            }
            byte[] payload = reply.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", reply.contentType() + "; charset=utf-8");
            reply.headers().forEach(exchange.getResponseHeaders()::set);
            exchange.sendResponseHeaders(reply.status(), payload.length);
            var output = exchange.getResponseBody();
            if (reply.held() == null) {
                output.write(payload);
                return;
            }
            output.write(payload[0]);
            output.flush();
            reply.held().started().countDown();
            try {
                if (reply.held().release().await(10, TimeUnit.SECONDS)) {
                    output.write(payload, 1, payload.length - 1);
                }
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }

    @Override
    public void close() {
        server.stop(0);
    }
}
