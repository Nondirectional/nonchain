package io.github.nondirectional.nonchain.elasticsearch;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.core.StreamReadConstraints;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.net.http.HttpTimeoutException;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

import static io.github.nondirectional.nonchain.elasticsearch.ElasticsearchException.require;

final class EsTransport implements AutoCloseable {
    static final int MAX_TEXT_LENGTH = 20_000_000;
    static final ObjectMapper JSON = new ObjectMapper(JsonFactory.builder()
            .streamReadConstraints(StreamReadConstraints.builder().maxStringLength(MAX_TEXT_LENGTH).build()).build())
            .enable(DeserializationFeature.FAIL_ON_READING_DUP_TREE_KEY)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS);
    private final HttpClient client;
    private final String base;
    private final Duration timeout;
    private final String authorization;

    EsTransport(URI endpoint, String index, String authorization, Duration timeout) {
        Objects.requireNonNull(endpoint, "endpoint");
        boolean tls = "https".equalsIgnoreCase(endpoint.getScheme());
        if ((!tls && !"http".equalsIgnoreCase(endpoint.getScheme())) || endpoint.getHost() == null
                || endpoint.getUserInfo() != null || endpoint.getRawQuery() != null || endpoint.getRawFragment() != null
                || !(endpoint.getRawPath().isEmpty() || endpoint.getRawPath().equals("/"))
                || endpoint.getPort() == 0 || endpoint.getPort() > 65535) {
            throw new IllegalArgumentException("Expected an HTTP(S) origin without credentials or a path");
        }
        if (index == null || !index.matches("[a-z0-9][a-z0-9._-]{0,254}")) {
            throw new IllegalArgumentException("Expected a single lowercase index name");
        }
        if (!timeout.isPositive()) {
            throw new IllegalArgumentException("Timeout must be positive");
        }
        if (authorization != null) {
            boolean local = "127.0.0.1".equals(endpoint.getHost()) || "[::1]".equals(endpoint.getHost());
            if (!tls && !local || authorization.isBlank() || !authorization.matches("[ -~]+")) {
                throw new IllegalArgumentException("Invalid authorization header or insecure origin");
            }
        }
        this.timeout = timeout;
        this.authorization = authorization;
        base = endpoint.resolve("/" + index).toASCIIString();
        client = HttpClient.newBuilder().connectTimeout(timeout).followRedirects(HttpClient.Redirect.NEVER).build();
    }

    record Response(int code, JsonNode body) {
        JsonNode expect(int expected) {
            if (code != expected || body.has("error")) {
                throw ElasticsearchException.status(code);
            }
            return body;
        }

        @Override
        public String toString() {
            return "Response[code=" + code + "]";
        }
    }

    Response send(String method, String path, JsonNode payload) {
        var request = HttpRequest.newBuilder(URI.create(base + path)).timeout(timeout)
                .header("Accept", "application/json");
        if (authorization != null) {
            request.header("Authorization", authorization);
        }
        try {
            if (payload == null) {
                request.method(method, HttpRequest.BodyPublishers.noBody());
            } else {
                request.header("Content-Type", "application/json");
                request.method(method, HttpRequest.BodyPublishers.ofByteArray(JSON.writeValueAsBytes(payload)));
            }
            var response = exchange(request.build());
            int code = response.statusCode();
            if (code != 200 && code != 201 && code != 404 && code != 409) {
                throw ElasticsearchException.status(code);
            }
            var body = JSON.readTree(response.body());
            require(body != null && body.isObject());
            return new Response(code, body);
        } catch (IOException malformed) {
            throw ElasticsearchException.malformed();
        }
    }

    // In JDK 21 the request timer can stop at response headers. Bound the complete body as well.
    private HttpResponse<byte[]> exchange(HttpRequest request) {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Elasticsearch request interrupted");
        }
        var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            return pending.get(TimeUnit.NANOSECONDS.convert(timeout), TimeUnit.NANOSECONDS);
        } catch (TimeoutException expired) {
            pending.cancel(true);
            throw ElasticsearchException.timeout();
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new CancellationException("Elasticsearch request interrupted");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof HttpTimeoutException) {
                throw ElasticsearchException.timeout();
            }
            if (failure.getCause() instanceof Error fatal) {
                throw fatal;
            }
            throw ElasticsearchException.transport();
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
