package io.github.nondirectional.nonchain.examples.openai;

import com.sun.net.httpserver.HttpServer;
import io.github.nondirectional.nonchain.openai.OpenAICompatibleModel;
import io.github.nondirectional.nonchain.openai.ProviderException;

import java.io.IOException;
import java.net.InetSocketAddress;
import java.util.concurrent.atomic.AtomicInteger;

import static java.nio.charset.StandardCharsets.UTF_8;

/** A real HTTP exchange using a temporary local endpoint and synthetic credentials. */
public final class MinimalChat {
    private MinimalChat() {}

    static String ask(String endpoint, String apiKey) {
        try (var model = OpenAICompatibleModel.builder()
                .endpoint(endpoint).apiKey(apiKey).model("qwen-plus").build()) {
            return model.chat("2 加 2 等于几？只返回数字。");
        }
    }

    record Result(String answer, int accepted, int rejected, ProviderException error) {}

    static Result run() throws IOException {
        var accepted = new AtomicInteger();
        var rejected = new AtomicInteger();
        var server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
        server.createContext("/v1/chat/completions", exchange -> {
            try (exchange) {
                var request = new String(exchange.getRequestBody().readAllBytes(), UTF_8);
                boolean ok = "Bearer demo-ok".equals(exchange.getRequestHeaders().getFirst("Authorization"))
                        && request.contains("qwen-plus") && request.contains("2 加 2");
                (ok ? accepted : rejected).incrementAndGet();
                String body = ok ? """
                        {"choices":[{"index":0,"message":{"role":"assistant","content":"4"},"finish_reason":"stop"}]}
                        """ : """
                        {"error":{"message":"demo-denied"}}
                        """;
                byte[] bytes = body.getBytes(UTF_8);
                exchange.getResponseHeaders().set("Content-Type", "application/json");
                exchange.sendResponseHeaders(ok ? 200 : 401, bytes.length);
                exchange.getResponseBody().write(bytes);
            }
        });
        server.start();
        try {
            String endpoint = "http://127.0.0.1:" + server.getAddress().getPort() + "/v1";
            String answer = ask(endpoint, "demo-ok");
            try {
                ask(endpoint, "demo-denied");
                throw new IllegalStateException("Expected a rejection");
            } catch (ProviderException error) {
                if (error.kind() != ProviderException.Kind.AUTHENTICATION) throw error;
                return new Result(answer, accepted.get(), rejected.get(), error);
            }
        } finally {
            server.stop(0);
        }
    }

    public static void main(String[] args) throws IOException {
        var result = run();
        System.out.println(result.answer() + "，拒绝凭据时返回 " + result.error().kind());
    }
}
