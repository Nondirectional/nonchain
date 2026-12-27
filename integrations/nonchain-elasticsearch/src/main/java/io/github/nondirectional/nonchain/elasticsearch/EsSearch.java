package io.github.nondirectional.nonchain.elasticsearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.nondirectional.nonchain.rag.ChunkRef;
import io.github.nondirectional.nonchain.rag.DocumentVersion;
import io.github.nondirectional.nonchain.rag.KnowledgeScope;
import io.github.nondirectional.nonchain.rag.SearchQuery;
import io.github.nondirectional.nonchain.rag.SearchResult;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

import static io.github.nondirectional.nonchain.elasticsearch.ElasticsearchException.require;
import static io.github.nondirectional.nonchain.elasticsearch.EsDocuments.integer;
import static io.github.nondirectional.nonchain.elasticsearch.EsTransport.JSON;

/** Select the best N parents and the best N matches of each. No other hit can be in the global top N. */
final class EsSearch {
    static final int MAX_WINDOW = 1000;
    private static final String COSINE = "Math.max(0.0, cosineSimilarity(params.v,'chunks.vector') + 1.0)";

    private EsSearch() {}

    static ObjectNode body(KnowledgeScope scope, SearchQuery query, boolean vector, int window) {
        var root = JSON.createObjectNode().put("size", window).put("track_total_hits", true);
        root.putArray("_source").add("tenant").add("kb").add("documentId").add("version").add("versionId");
        sort(root, "versionId");
        var bool = root.putObject("query").putObject("bool");
        var filters = bool.putArray("filter");
        filters.addObject().putObject("term").put("tenant", EsFields.keyword(scope.tenantId()));
        filters.addObject().putObject("term").put("kb", EsFields.keyword(scope.knowledgeBaseId()));
        if (!query.documentIds().isEmpty()) {
            var ids = filters.addObject().putObject("terms").putArray("documentId");
            query.documentIds().forEach(id -> ids.add(EsFields.keyword(id)));
        }
        var nested = bool.putObject("must").putObject("nested").put("path", "chunks").put("score_mode", "max");
        var inner = nested.putObject("inner_hits").put("name", "parts").put("size", window);
        inner.putObject("_source").putArray("includes").add("chunks.chunkIndex").add("chunks.chunkId")
                .add("chunks.text").add("chunks.fields");
        sort(inner, "chunks.chunkIndex");
        var lane = nested.putObject("query");
        ObjectNode predicate;
        if (vector) {
            var scoring = lane.putObject("script_score");
            scoring.putObject("script").put("source", COSINE).putObject("params")
                    .set("v", JSON.valueToTree(EsDocuments.unit(query.vector())));
            predicate = scoring.putObject("query").putObject("bool");
        } else {
            predicate = lane.putObject("bool");
            predicate.putObject("must").putObject("match").put("chunks.text", query.text());
        }
        var conditions = predicate.putArray("filter");
        if (!query.chunkIds().isEmpty()) {
            var ids = conditions.addObject().putObject("terms").putArray("chunks.chunkId");
            query.chunkIds().forEach(id -> ids.add(EsFields.keyword(id)));
        }
        if (query.metadataFilter() != null) {
            conditions.add(EsFilters.compile(query.metadataFilter()));
        }
        return root;
    }

    private static void sort(ObjectNode query, String tieBreaker) {
        var order = query.putArray("sort");
        order.addObject().put("_score", "desc");
        order.addObject().put(tieBreaker, "asc");
    }

    static List<SearchResult> decode(JsonNode body, String index, KnowledgeScope scope, SearchQuery query, int window) {
        var shards = body.path("_shards");
        if (body.path("timed_out").booleanValue()) {
            throw ElasticsearchException.timeout();
        }
        require(body.path("timed_out").isBoolean()
                && (!body.has("terminated_early") || body.path("terminated_early").isBoolean()
                && !body.path("terminated_early").booleanValue())
                && integer(shards.path("failed")) == 0 && integer(shards.path("total")) > 0
                && integer(shards.path("successful")) == integer(shards.path("total")));
        var results = new ArrayList<SearchResult>();
        var versionIds = new HashMap<DocumentVersion, String>();
        try {
            for (var parent : hits(body.path("hits"), window)) {
                var key = EsDocuments.readKey(parent.path("_source"), scope);
                var id = key.id();
                double top = score(parent, index, id);
                require(versionIds.putIfAbsent(key, id) == null && id.equals(parent.path("sort").path(1).textValue()));
                var parts = hits(parent.at("/inner_hits/parts/hits"), window);
                require(!parts.isEmpty());
                var offsets = new HashSet<Integer>();
                for (var part : parts) {
                    var nested = part.path("_nested");
                    int offset = integer(nested.path("offset"));
                    require("chunks".equals(nested.path("field").textValue()) && offsets.add(offset)
                            && offset == integer(part.path("sort").path(1)));
                    var ref = new ChunkRef(key, offset);
                    var entry = EsDocuments.readEntry(part.path("_source"), ref);
                    double value = score(part, index, id);
                    require(query.matches(ref, entry) && (offsets.size() == 1 ? value == top : value <= top));
                    results.add(new SearchResult(ref, entry, value));
                }
            }
        } catch (IllegalArgumentException invalid) {
            throw ElasticsearchException.malformed();
        }
        results.sort(Comparator.comparingDouble(SearchResult::score).reversed()
                .thenComparing(hit -> versionIds.get(hit.ref().document())).thenComparingInt(hit -> hit.ref().chunkIndex()));
        return results;
    }

    private static JsonNode hits(JsonNode page, int window) {
        var hits = page.path("hits");
        var total = page.path("total");
        var count = total.path("value");
        require("eq".equals(total.path("relation").textValue())
                && count.isIntegralNumber() && count.canConvertToLong() && count.longValue() >= 0
                && hits.isArray() && hits.size() == Math.min(window, count.longValue()));
        return hits;
    }

    private static double score(JsonNode hit, String index, String id) {
        var sort = hit.path("sort");
        // Elasticsearch can leave _score null when an explicit sort is present.
        var value = sort.path(0);
        require(index.equals(hit.path("_index").textValue()) && id.equals(hit.path("_id").textValue())
                && sort.isArray() && sort.size() == 2 && value.isNumber()
                && Double.isFinite(value.doubleValue()) && value.doubleValue() >= 0);
        return value.doubleValue();
    }
}
