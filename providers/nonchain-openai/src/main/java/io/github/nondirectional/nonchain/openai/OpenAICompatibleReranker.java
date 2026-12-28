package io.github.nondirectional.nonchain.openai;

import com.fasterxml.jackson.core.StreamReadFeature;
import com.fasterxml.jackson.databind.DeserializationFeature;
import com.fasterxml.jackson.databind.json.JsonMapper;
import io.github.nondirectional.nonchain.model.RerankModel;

import java.io.IOException;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CancellationException;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;

/** Calls the compatible /rerank extension without exposing document or search types. */
public final class OpenAICompatibleReranker implements RerankModel, AutoCloseable {
    private static final JsonMapper JSON = JsonMapper.builder().enable(StreamReadFeature.STRICT_DUPLICATE_DETECTION)
            .enable(DeserializationFeature.FAIL_ON_TRAILING_TOKENS).build();

    private final URI endpoint;
    private final String apiKey;
    private final String model;
    private final Duration timeout;
    private final HttpClient client;

    public OpenAICompatibleReranker(String endpoint, String apiKey, String model) {
        this(endpoint, apiKey, model, Duration.ofMinutes(3));
    }

    OpenAICompatibleReranker(String endpoint, String apiKey, String model, Duration timeout) {
        if (model == null || model.isBlank()) {
            throw new IllegalArgumentException("Model name must not be blank");
        }
        this.endpoint = URI.create(OpenAIClients.baseUrl(endpoint) + "/rerank");
        this.apiKey = OpenAIClients.checkedKey(apiKey);
        this.model = model;
        this.timeout = timeout;
        this.client = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(30))
                .followRedirects(HttpClient.Redirect.NEVER).build();
    }

    @Override
    public List<Score> score(String query, List<String> documents, int topN) {
        if (query == null || query.isBlank()) {
            throw new IllegalArgumentException("Query must not be blank");
        }
        var candidates = List.copyOf(documents);
        if (candidates.isEmpty()) {
            return List.of();
        }
        var body = JSON.createObjectNode().put("model", model).put("query", query);
        var texts = body.putArray("documents");
        candidates.forEach(texts::add);
        if (topN > 0 && topN < candidates.size()) {
            body.put("top_n", topN);
        }
        var builder = HttpRequest.newBuilder(endpoint).timeout(timeout)
                .header("Content-Type", "application/json; charset=utf-8")
                .POST(HttpRequest.BodyPublishers.ofString(body.toString()));
        if (apiKey != null) {
            builder.header("Authorization", "Bearer " + apiKey);
        }
        var response = exchange(builder.build());
        if (response.statusCode() < 200 || response.statusCode() >= 300) {
            throw ProviderException.http(response.statusCode());
        }
        return decode(response.body());
    }

    private HttpResponse<byte[]> exchange(HttpRequest request) {
        if (Thread.currentThread().isInterrupted()) {
            throw new CancellationException("Rerank interrupted");
        }
        // The JDK 21 request timer can stop at response headers. Bound the complete body as well.
        var pending = client.sendAsync(request, HttpResponse.BodyHandlers.ofByteArray());
        try {
            return pending.get(TimeUnit.NANOSECONDS.convert(timeout), TimeUnit.NANOSECONDS);
        } catch (TimeoutException expired) {
            pending.cancel(true);
            throw ProviderException.transport();
        } catch (InterruptedException interrupted) {
            pending.cancel(true);
            Thread.currentThread().interrupt();
            throw new CancellationException("Rerank interrupted");
        } catch (ExecutionException failure) {
            if (failure.getCause() instanceof Error fatal) {
                throw fatal;
            }
            throw ProviderException.transport();
        }
    }

    private static List<Score> decode(byte[] response) {
        try {
            var results = JSON.readTree(response).path("results");
            if (!results.isArray()) {
                throw ProviderException.protocol();
            }
            var scores = new ArrayList<Score>();
            for (var row : results) {
                var index = row.path("index");
                var score = row.path("relevance_score");
                if (!index.isIntegralNumber() || !index.canConvertToInt() || !score.isNumber()
                        || !Double.isFinite(score.doubleValue())) {
                    throw ProviderException.protocol();
                }
                scores.add(new Score(index.intValue(), score.doubleValue()));
            }
            return List.copyOf(scores);
        } catch (IOException malformed) {
            throw ProviderException.protocol();
        }
    }

    @Override
    public void close() {
        client.close();
    }
}
