package io.github.nondirectional.nonchain.elasticsearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.sun.net.httpserver.HttpExchange;
import com.sun.net.httpserver.HttpServer;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

final class ElasticFixture implements AutoCloseable {
    record Request(String method, String path, JsonNode body, String authorization) {}
    private record Response(int code, String body, long delay, boolean blockBody) {}
    private final CountDownLatch startedBody = new CountDownLatch(1);
    private final CountDownLatch releaseBody = new CountDownLatch(1);

    static final ObjectMapper JSON = new ObjectMapper();
    private final HttpServer server;
    private final List<Request> requests = new CopyOnWriteArrayList<>();
    private final ConcurrentLinkedQueue<Response> responses = new ConcurrentLinkedQueue<>();

    ElasticFixture() throws IOException {
        server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/", this::handle);
        server.start();
    }

    URI uri() {
        return URI.create("http://127.0.0.1:" + server.getAddress().getPort());
    }

    void reply(int code, String body) {
        responses.add(new Response(code, body, 0, false));
    }

    void delay(long ms) {
        responses.add(new Response(200, "{}", ms, false));
    }

    void disconnect() {
        responses.add(new Response(0, "", 0, false));
    }

    void holdBody(String body) {
        responses.add(new Response(200, body, 0, true));
    }

    boolean startedBody() throws InterruptedException {
        return startedBody.await(5, TimeUnit.SECONDS);
    }

    void finishBody() {
        releaseBody.countDown();
    }

    List<Request> requests() {
        return List.copyOf(requests);
    }

    private void handle(HttpExchange exchange) throws IOException {
        try (exchange) {
            var bytes = exchange.getRequestBody().readAllBytes();
            requests.add(new Request(exchange.getRequestMethod(), exchange.getRequestURI().toString(),
                    bytes.length == 0 ? null : JSON.readTree(bytes), exchange.getRequestHeaders().getFirst("Authorization")));
            var response = responses.remove();
            if (response.code() == 0) {
                return;
            }
            if (response.delay() > 0) {
                try {
                    Thread.sleep(response.delay());
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
            }
            if (response.code() == 307) {
                exchange.getResponseHeaders().set("Location", uri() + "/redirected");
            }
            byte[] data = response.body().getBytes(StandardCharsets.UTF_8);
            exchange.getResponseHeaders().set("Content-Type", "application/json");
            exchange.sendResponseHeaders(response.code(), data.length);
            var output = exchange.getResponseBody();
            if (response.blockBody()) {
                output.write(data[0]);
                output.flush();
                startedBody.countDown();
                try {
                    releaseBody.await(10, TimeUnit.SECONDS);
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    return;
                }
                output.write(data, 1, data.length - 1);
            } else {
                output.write(data);
            }
        }
    }

    @Override
    public void close() {
        finishBody();
        server.stop(0);
    }
}
