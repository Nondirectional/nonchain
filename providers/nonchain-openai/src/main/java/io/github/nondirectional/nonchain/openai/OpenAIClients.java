package io.github.nondirectional.nonchain.openai;

import com.openai.client.OpenAIClient;
import com.openai.client.OpenAIClientImpl;
import com.openai.core.ClientOptions;
import com.openai.core.LogLevel;
import com.openai.core.Timeout;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.RequestBody;
import okio.BufferedSink;

import java.io.IOException;
import java.net.URI;
import java.time.Duration;
import java.util.Objects;
import java.util.concurrent.atomic.AtomicBoolean;

/** Owns clients constructed here. Injected clients stay under the caller's control. */
final class OpenAIClients implements AutoCloseable {
    private final OpenAIClient client;
    private final boolean owned;
    private final AtomicBoolean closed = new AtomicBoolean();

    private OpenAIClients(OpenAIClient client, boolean owned) {
        this.client = Objects.requireNonNull(client, "client");
        this.owned = owned;
    }

    static OpenAIClients borrow(OpenAIClient client) {
        return new OpenAIClients(client, false);
    }

    static OpenAIClients connect(String endpoint, String apiKey) {
        var base = baseUrl(endpoint);
        var key = checkedKey(apiKey);
        var client = ProviderException.sdk(() -> ownedClient(base, key));
        return new OpenAIClients(client, true);
    }

    private static OpenAIClient ownedClient(String base, String key) {
        var timeout = Timeout.builder().request(Duration.ofMinutes(3)).build();
        var http = new OkHttpClient.Builder()
                .connectTimeout(timeout.connect()).readTimeout(timeout.read())
                .writeTimeout(timeout.write()).callTimeout(timeout.request())
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .addInterceptor(chain -> {
                    var request = chain.request();
                    var body = request.body();
                    if (body != null) {
                        request = request.newBuilder().method(request.method(), new SingleUseBody(body)).build();
                    }
                    return chain.proceed(request);
                }).build();
        var options = ClientOptions.builder().baseUrl(base)
                .httpClient(new com.openai.client.okhttp.OkHttpClient(http))
                // The SDK reads OPENAI_LOG even without fromEnv(). DEBUG would expose private messages.
                .logLevel(LogLevel.OFF)
                .apiKey(key == null ? "local" : key)
                .timeout(timeout).maxRetries(0).build();
        return new OpenAIClientImpl(options);
    }

    /** OkHttp can replay a repeatable POST on 503 with Retry-After: 0 even with SDK retries disabled. */
    private static final class SingleUseBody extends RequestBody {
        private final RequestBody body;

        SingleUseBody(RequestBody body) {
            this.body = body;
        }

        @Override
        public boolean isOneShot() {
            return true;
        }

        @Override
        public MediaType contentType() {
            return body.contentType();
        }

        @Override
        public long contentLength() throws IOException {
            return body.contentLength();
        }

        @Override
        public void writeTo(BufferedSink sink) throws IOException {
            body.writeTo(sink);
        }
    }

    static String checkedKey(String key) {
        if (key != null && (key.isBlank() || key.chars().anyMatch(c -> c < 33 || c > 126))) {
            throw new IllegalArgumentException("Invalid API key");
        }
        return key;
    }

    static String baseUrl(String endpoint) {
        if (endpoint != null && !endpoint.isBlank()) {
            try {
                var uri = URI.create(endpoint);
                if (uri.getHost() != null && uri.getUserInfo() == null && uri.getQuery() == null
                        && uri.getFragment() == null && uri.getPort() <= 65535 && uri.getPort() != 0
                        && ("http".equalsIgnoreCase(uri.getScheme()) || "https".equalsIgnoreCase(uri.getScheme()))) {
                    return uri.toASCIIString().replaceFirst("/+$", "");
                }
            } catch (IllegalArgumentException invalid) {
                // Do not include the original URL or URI parser exception in diagnostics.
            }
        }
        throw new IllegalArgumentException("Expected an HTTP(S) base URL without credentials, query or fragment");
    }

    OpenAIClient client() {
        if (closed.get()) {
            throw new IllegalStateException("Provider client is closed");
        }
        return client;
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true) && owned) {
            ProviderException.sdk(() -> {
                client.close();
                return null;
            });
        }
    }
}
