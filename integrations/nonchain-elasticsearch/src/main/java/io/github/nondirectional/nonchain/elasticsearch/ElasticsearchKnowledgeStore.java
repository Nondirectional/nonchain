package io.github.nondirectional.nonchain.elasticsearch;

import io.github.nondirectional.nonchain.rag.DocumentVersion;
import io.github.nondirectional.nonchain.rag.IndexedDocument;
import io.github.nondirectional.nonchain.rag.KnowledgeScope;
import io.github.nondirectional.nonchain.rag.Recall;
import io.github.nondirectional.nonchain.rag.RecallBackend;
import io.github.nondirectional.nonchain.rag.RetrievalWindows;
import io.github.nondirectional.nonchain.rag.SearchQuery;
import io.github.nondirectional.nonchain.rag.SearchResult;

import java.net.URI;
import java.time.Duration;
import java.util.List;
import java.util.Objects;
import java.util.Optional;

import static io.github.nondirectional.nonchain.elasticsearch.ElasticsearchException.require;

/** A single host-authorized Elasticsearch view. Owns its HTTP client. */
public final class ElasticsearchKnowledgeStore implements RecallBackend, AutoCloseable {
    private final KnowledgeScope scope;
    private final int dimensions;
    private final String index;
    private final EsTransport transport;

    private ElasticsearchKnowledgeStore(Builder builder) {
        scope = Objects.requireNonNull(builder.scope, "scope");
        dimensions = builder.dimensions;
        if (dimensions <= 0) {
            throw new IllegalArgumentException("Vector dimensions must be positive");
        }
        index = builder.index;
        transport = new EsTransport(builder.endpoint, index, builder.authorization, builder.timeout);
    }

    public static Builder builder() {
        return new Builder();
    }

    @Override
    public KnowledgeScope scope() {
        return scope;
    }

    /** Provision a fresh physical index once. Existing indices are never silently remapped. */
    public void createIndex() {
        var body = transport.send("PUT", "", EsDocuments.mapping(dimensions)).expect(200);
        require(index.equals(body.path("index").textValue())
                && body.path("acknowledged").isBoolean() && body.path("acknowledged").booleanValue()
                && body.path("shards_acknowledged").isBoolean() && body.path("shards_acknowledged").booleanValue());
    }

    @Override
    public Optional<IndexedDocument> find(DocumentVersion key) {
        scope.require(key);
        var id = key.id();
        var response = transport.send("GET", "/_doc/" + id, null);
        var body = response.body();
        if (response.code() != 200 && (response.code() != 404 || body.has("error"))) {
            throw ElasticsearchException.status(response.code());
        }
        require(index.equals(body.path("_index").textValue()) && id.equals(body.path("_id").textValue())
                && body.path("found").isBoolean() && !body.has("error"));
        if (response.code() == 404 && !body.path("found").booleanValue() && !body.has("_source")) {
            return Optional.empty();
        }
        require(response.code() == 200 && body.path("found").booleanValue());
        return Optional.of(EsDocuments.decode(body.path("_source"), key, dimensions));
    }

    @Override
    public IndexedDocument putIfAbsent(IndexedDocument document) {
        scope.require(document.key());
        if (document.dimensions() != dimensions) {
            throw new IllegalArgumentException("Unexpected vector dimensions for the index");
        }
        var id = document.key().id();
        var response = transport.send("PUT", "/_create/" + id + "?refresh=true", EsDocuments.encode(document));
        if (response.code() == 409 && "version_conflict_engine_exception".equals(
                response.body().at("/error/type").textValue())) {
            return find(document.key()).orElseThrow(ElasticsearchException::malformed);
        }
        var body = response.expect(201);
        require(index.equals(body.path("_index").textValue()) && id.equals(body.path("_id").textValue())
                && "created".equals(body.path("result").textValue())
                && EsDocuments.integer(body.at("/_shards/failed")) == 0
                && EsDocuments.integer(body.at("/_shards/successful")) > 0);
        return document;
    }

    @Override
    public Recall recall(SearchQuery query, RetrievalWindows windows) {
        Objects.requireNonNull(windows, "windows");
        if (!query.includes(scope)) {
            return new Recall(List.of(), List.of());
        }
        if (query.hasVector() && query.vector().length != dimensions) {
            throw new IllegalArgumentException("Unexpected query vector dimensions");
        }
        if (query.hasVector() && windows.vectorWindow() > EsSearch.MAX_WINDOW
                || query.hasText() && windows.keywordWindow() > EsSearch.MAX_WINDOW) {
            throw new IllegalArgumentException("Requested window exceeds the index limit");
        }
        List<SearchResult> vectors = query.hasVector() ? search(query, true, windows.vectorWindow()) : List.of();
        List<SearchResult> keywords = query.hasText() ? search(query, false, windows.keywordWindow()) : List.of();
        try {
            return new Recall(vectors, keywords).limit(windows);
        } catch (IllegalArgumentException inconsistent) {
            throw ElasticsearchException.malformed();
        }
    }

    private List<SearchResult> search(SearchQuery query, boolean vector, int window) {
        var request = EsSearch.body(scope, query, vector, window);
        var response = transport.send("POST", "/_search", request).expect(200);
        return EsSearch.decode(response, index, scope, query, window);
    }

    @Override
    public void close() {
        transport.close();
    }

    public static final class Builder {
        private URI endpoint;
        private String index;
        private KnowledgeScope scope;
        private int dimensions;
        private Duration timeout = Duration.ofSeconds(30);
        private String authorization;

        private Builder() {}

        /** An HTTP(S) origin without credentials, query or path. */
        public Builder endpoint(URI endpoint) {
            this.endpoint = endpoint;
            return this;
        }

        public Builder index(String index) {
            this.index = index;
            return this;
        }

        public Builder scope(KnowledgeScope scope) {
            this.scope = scope;
            return this;
        }

        public Builder dimensions(int dimensions) {
            this.dimensions = dimensions;
            return this;
        }

        public Builder timeout(Duration timeout) {
            this.timeout = timeout;
            return this;
        }

        /** Optional Authorization header. Use HTTPS outside the loopback interface. */
        public Builder authorization(String value) {
            authorization = value;
            return this;
        }

        public ElasticsearchKnowledgeStore build() {
            return new ElasticsearchKnowledgeStore(this);
        }
    }
}
