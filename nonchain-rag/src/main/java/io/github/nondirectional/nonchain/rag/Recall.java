package io.github.nondirectional.nonchain.rag;

import java.util.HashMap;
import java.util.HashSet;
import java.util.List;

/** Complete, individually ranked backend responses. Validate both lanes before applying any window. */
public record Recall(List<SearchResult> vectors, List<SearchResult> keywords) {
    public Recall {
        vectors = List.copyOf(vectors);
        keywords = List.copyOf(keywords);
        var entries = new HashMap<ChunkRef, IndexEntry>();
        for (var hit : vectors) {
            if (entries.putIfAbsent(hit.ref(), hit.entry()) != null) {
                throw new IllegalArgumentException("Duplicate vector result");
            }
        }
        var seen = new HashSet<ChunkRef>();
        for (var hit : keywords) {
            var previous = entries.get(hit.ref());
            if (!seen.add(hit.ref()) || previous != null && !previous.equals(hit.entry())) {
                throw new IllegalArgumentException("Ambiguous source in recall results");
            }
        }
    }

    /** Apply per-lane windows only after all raw sources have been checked together. */
    public Recall limit(RetrievalWindows windows) {
        if (vectors.size() <= windows.vectorWindow() && keywords.size() <= windows.keywordWindow()) {
            return this;
        }
        return new Recall(vectors.subList(0, Math.min(windows.vectorWindow(), vectors.size())),
                keywords.subList(0, Math.min(windows.keywordWindow(), keywords.size())));
    }

    @Override
    public String toString() {
        return "Recall[vectors=" + vectors.size() + ", keywords=" + keywords.size() + "]";
    }
}
