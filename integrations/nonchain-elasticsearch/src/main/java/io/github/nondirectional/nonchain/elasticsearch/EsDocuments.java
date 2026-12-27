package io.github.nondirectional.nonchain.elasticsearch;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import io.github.nondirectional.nonchain.rag.ChunkRef;
import io.github.nondirectional.nonchain.rag.DocumentVersion;
import io.github.nondirectional.nonchain.rag.IndexEntry;
import io.github.nondirectional.nonchain.rag.IndexedChunk;
import io.github.nondirectional.nonchain.rag.IndexedDocument;
import io.github.nondirectional.nonchain.rag.KnowledgeScope;

import java.util.ArrayList;
import java.util.Arrays;

import static io.github.nondirectional.nonchain.elasticsearch.ElasticsearchException.require;
import static io.github.nondirectional.nonchain.elasticsearch.EsTransport.JSON;

final class EsDocuments {
    private EsDocuments() {}

    static ObjectNode mapping(int dimensions) {
        var body = JSON.createObjectNode();
        body.putObject("settings").put("index.mapping.exclude_source_vectors", false)
                .put("index.max_inner_result_window", EsSearch.MAX_WINDOW);
        var root = body.putObject("mappings").put("dynamic", "strict").putObject("properties");
        for (String key : new String[] { "tenant", "kb", "documentId", "version", "versionId" }) {
            root.putObject(key).put("type", "keyword");
        }
        var chunks = root.putObject("chunks").put("type", "nested").putObject("properties");
        chunks.putObject("chunkIndex").put("type", "integer");
        chunks.putObject("chunkId").put("type", "keyword");
        chunks.putObject("text").put("type", "text").put("analyzer", "standard");
        chunks.putObject("original").put("type", "double").put("index", false).put("doc_values", false);
        chunks.putObject("vector").put("type", "dense_vector").put("element_type", "float")
                .put("dims", dimensions).put("index", false);
        var fields = chunks.putObject("fields").put("type", "nested").putObject("properties");
        for (String key : new String[] { "k", "s", "n" }) {
            fields.putObject(key).put("type", "keyword");
        }
        fields.putObject("b").put("type", "boolean");
        fields.putObject("literal").put("type", "keyword").put("index", false).put("doc_values", false);
        return body;
    }

    static ObjectNode encode(IndexedDocument document) {
        var key = document.key();
        var root = JSON.createObjectNode().put("tenant", EsFields.keyword(key.scope().tenantId()))
                .put("kb", EsFields.keyword(key.scope().knowledgeBaseId()))
                .put("documentId", EsFields.keyword(key.documentId())).put("version", EsFields.keyword(key.version()))
                .put("versionId", key.id());
        var chunks = root.putArray("chunks");
        for (var chunk : document.chunks()) {
            if (chunk.entry().text().length() > EsTransport.MAX_TEXT_LENGTH) {
                throw new IllegalArgumentException("Chunk text exceeds the JSON read limit");
            }
            var value = chunks.addObject().put("chunkIndex", chunk.ref().chunkIndex())
                    .put("chunkId", chunk.ref().id()).put("text", chunk.entry().text());
            value.set("fields", EsFields.encode(chunk.entry().metadata()));
            var original = chunk.vector();
            value.set("original", JSON.valueToTree(original));
            value.set("vector", JSON.valueToTree(unit(original)));
        }
        return root;
    }

    // ES computes magnitudes in float. Normalize in double so large and subnormal vectors stay usable.
    static float[] unit(float[] values) {
        double squares = 0;
        for (double value : values) {
            squares += value * value;
        }
        double length = Math.sqrt(squares);
        var result = new float[values.length];
        for (int i = 0; i < result.length; i++) {
            result[i] = (float) (values[i] / length);
        }
        return result;
    }

    private static float[] readVector(JsonNode vector, int dimensions) {
        require(vector.isArray() && vector.size() == dimensions);
        var values = new float[dimensions];
        for (int i = 0; i < dimensions; i++) {
            require(vector.get(i).isNumber());
            values[i] = vector.get(i).floatValue();
        }
        return values;
    }

    static DocumentVersion readKey(JsonNode root, KnowledgeScope scope) {
        require(scope.tenantId().equals(root.path("tenant").textValue())
                && scope.knowledgeBaseId().equals(root.path("kb").textValue()));
        var key = new DocumentVersion(scope, text(root, "documentId"), text(root, "version"));
        require(key.id().equals(root.path("versionId").textValue()));
        return key;
    }

    static int integer(JsonNode value) {
        require(value.isIntegralNumber() && value.canConvertToInt());
        return value.intValue();
    }

    static String text(JsonNode source, String field) {
        require(source.path(field).isTextual());
        return source.path(field).textValue();
    }

    static IndexEntry readEntry(JsonNode source, ChunkRef ref) {
        require(integer(source.path("chunkIndex")) == ref.chunkIndex()
                && ref.id().equals(source.path("chunkId").textValue()));
        String content = text(source, "text");
        require(content.length() <= EsTransport.MAX_TEXT_LENGTH);
        return new IndexEntry(content, EsFields.decode(source.path("fields")));
    }

    static IndexedDocument decode(JsonNode root, DocumentVersion key, int dimensions) {
        try {
            require(readKey(root, key.scope()).equals(key));
            var chunks = new ArrayList<IndexedChunk>();
            require(root.path("chunks").isArray());
            for (var source : root.path("chunks")) {
                var ref = new ChunkRef(key, chunks.size());
                var entry = readEntry(source, ref);
                var values = readVector(source.path("original"), dimensions);
                chunks.add(IndexedChunk.fromVector(ref, entry, values));
                require(Arrays.equals(unit(values), readVector(source.path("vector"), dimensions)));
            }
            return new IndexedDocument(key, chunks);
        } catch (IllegalArgumentException invalid) {
            throw ElasticsearchException.malformed();
        }
    }
}
