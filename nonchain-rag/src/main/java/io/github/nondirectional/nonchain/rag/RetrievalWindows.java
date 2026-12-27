package io.github.nondirectional.nonchain.rag;

/** Maximum hits requested per lane, maximum fused candidates and the final result limit. */
public record RetrievalWindows(int vectorWindow, int keywordWindow, int candidateCount, int topK) {
    public RetrievalWindows {
        if (topK < 1 || candidateCount < topK || vectorWindow < candidateCount || keywordWindow < candidateCount) {
            throw new IllegalArgumentException("Require 1 <= topK <= candidateCount <= each recall window");
        }
    }

    public static RetrievalWindows defaults() {
        return new RetrievalWindows(50, 50, 10, 3);
    }
}
