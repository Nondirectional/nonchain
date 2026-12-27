package io.github.nondirectional.nonchain.document;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Runs the secondary splitter on text only, keeping the original source and heading path. */
public final class CompositeDocumentSplitter implements DocumentSplitter {
    private final DocumentSplitter primary;
    private final DocumentSplitter secondary;

    public CompositeDocumentSplitter(DocumentSplitter primary, DocumentSplitter secondary) {
        this.primary = Objects.requireNonNull(primary);
        this.secondary = Objects.requireNonNull(secondary);
    }

    @Override
    public boolean oversized(TextChunk chunk) {
        return primary.oversized(chunk) || secondary.oversized(chunk);
    }

    @Override
    public List<TextChunk> split(ParsedDocument document) {
        var result = new ArrayList<TextChunk>();
        int parentIndex = 0;
        for (var parent : primary.split(document)) {
            if (parent.elementType() != ElementType.TEXT) {
                var fields = new LinkedHashMap<>(parent.metadata());
                fields.put("chunkIndex", result.size());
                fields.put("parentChunkIndex", parentIndex);
                if (secondary.oversized(parent)) {
                    fields.put("oversized", true);
                }
                result.add(new TextChunk(parent.content(), parent.elementType(), fields));
            } else {
                for (var part : secondary.split(parent.content())) {
                    var fields = new LinkedHashMap<>(parent.metadata());
                    part.metadata().forEach((key, value) -> {
                        if (!Chunks.ORIGIN.contains(key)) {
                            fields.put(key, value);
                        }
                    });
                    locate(parent.metadata(), part.metadata(), fields);
                    fields.put("chunkIndex", result.size());
                    fields.put("parentChunkIndex", parentIndex);
                    result.add(new TextChunk(part.content(), part.elementType(), fields));
                }
            }
            parentIndex++;
        }
        return List.copyOf(result);
    }

    private static void locate(Map<String, Object> parent, Map<String, Object> child, Map<String, Object> fields) {
        // A section may contain several elements and synthetic line breaks.
        if (parent.containsKey("firstElementIndex")) {
            fields.remove("partOffset");
            fields.remove("segmentOffset");
            return;
        }
        // Once text has been generated, offsets within it no longer locate the source.
        if (Boolean.TRUE.equals(parent.get("generated"))) {
            fields.put("generated", true);
            fields.remove("partOffset");
            fields.remove("segmentOffset");
            if (parent.containsKey("segmentOffset")) {
                fields.put("segmentOffset", parent.get("segmentOffset"));
            }
            return;
        }
        int base = parent.get("partOffset") instanceof Integer offset ? offset : 0;
        if (child.get("segmentOffset") instanceof Integer segment) {
            fields.put("segmentOffset", Math.addExact(base, segment));
        }
        if (Boolean.TRUE.equals(child.get("generated"))) {
            fields.remove("partOffset");
        } else if (child.get("partOffset") instanceof Integer offset) {
            fields.put("partOffset", Math.addExact(base, offset));
        }
    }
}
