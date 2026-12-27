package io.github.nondirectional.nonchain.rag;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;

/**
 * Source order, without ranking. Bounds describe the returned chunks and are null
 * for an empty result. Flags refer to material outside the requested window.
 */
public record ContextExpansionResult(List<SearchResult> chunks, Integer startChunkIndex, Integer endChunkIndex,
                                     boolean hasPrevious, boolean hasNext) {
    public ContextExpansionResult {
        chunks = List.copyOf(chunks);
        Integer first = chunks.isEmpty() ? null : chunks.getFirst().ref().chunkIndex();
        Integer last = chunks.isEmpty() ? null : chunks.getLast().ref().chunkIndex();
        if (!Objects.equals(first, startChunkIndex) || !Objects.equals(last, endChunkIndex)) {
            throw new IllegalArgumentException("Bounds must match the returned positions");
        }
        int previous = -1;
        for (var chunk : chunks) {
            var ref = chunk.ref();
            if (ref.chunkIndex() <= previous || !ref.document().equals(chunks.getFirst().ref().document())) {
                throw new IllegalArgumentException("Expected ordered chunks of a single version");
            }
            previous = ref.chunkIndex();
        }
    }

    static ContextExpansionResult expand(IndexedDocument document, ContextExpansionRequest request) {
        if (!document.key().equals(request.center().document())) {
            throw new IllegalStateException("Storage returned the wrong document version");
        }
        int size = document.chunks().size();
        int center = request.center().chunkIndex();
        if (center >= size) {
            throw new IllegalArgumentException("Unknown center chunk");
        }
        int start = Math.max(0, center - request.before());
        int end = (int) Math.min(size - 1, (long) center + request.after());
        var result = new ArrayList<SearchResult>();
        for (int i = start; i <= end; i++) {
            if (i != center || request.includeCenter()) {
                var chunk = document.chunks().get(i);
                result.add(new SearchResult(chunk.ref(), chunk.entry(), 0));
            }
        }
        return new ContextExpansionResult(result, result.isEmpty() ? null : result.getFirst().ref().chunkIndex(),
                result.isEmpty() ? null : result.getLast().ref().chunkIndex(), start > 0, end < size - 1);
    }
}
