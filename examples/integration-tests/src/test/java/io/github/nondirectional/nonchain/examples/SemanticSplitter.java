package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.document.CompositeDocumentSplitter;
import io.github.nondirectional.nonchain.document.DocumentSplitter;
import io.github.nondirectional.nonchain.document.ElementType;
import io.github.nondirectional.nonchain.document.ParsedDocument;
import io.github.nondirectional.nonchain.document.RecursiveCharacterSplitter;
import io.github.nondirectional.nonchain.document.TextChunk;
import io.github.nondirectional.nonchain.document.TextElement;
import io.github.nondirectional.nonchain.model.Embedding;
import io.github.nondirectional.nonchain.model.EmbeddingModel;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.regex.Pattern;

/** Groups sentences within each source element. Models never receive atomic items. */
final class SemanticSplitter implements DocumentSplitter {
    private static final Pattern SENTENCES = Pattern.compile("(?<=[。？！.?!\\n])");

    private final EmbeddingModel model;
    private final int buffer;
    private final double threshold;
    private final int maximum;

    SemanticSplitter(EmbeddingModel model, int buffer, double threshold, int maximum) {
        this.model = Objects.requireNonNull(model);
        if (buffer <= 0 || !(threshold >= -1 && threshold <= 1) || maximum < 0) {
            throw new IllegalArgumentException("Invalid semantic split settings");
        }
        this.buffer = buffer;
        this.threshold = threshold;
        this.maximum = maximum;
    }

    @Override
    public boolean oversized(TextChunk chunk) {
        return maximum > 0 && chunk.elementType() != ElementType.IMAGE
                && chunk.content().codePointCount(0, chunk.content().length()) > maximum;
    }

    @Override
    public List<TextChunk> split(ParsedDocument document) {
        DocumentSplitter semantic = new CompositeDocumentSplitter(DocumentSplitter.elements(), this::section);
        if (maximum > 0) {
            var limit = RecursiveCharacterSplitter.builder().chunkSize(maximum).chunkOverlap(0).build();
            semantic = new CompositeDocumentSplitter(semantic, limit);
        }
        return semantic.split(document);
    }

    private List<TextChunk> section(ParsedDocument document) {
        String text = ((TextElement) document.elements().getFirst()).content();
        var groups = new ArrayList<String>();
        var current = new StringBuilder();
        int sentences = 0;
        for (String sentence : SENTENCES.split(text)) {
            current.append(sentence);
            if (!sentence.isBlank() && ++sentences == buffer) {
                groups.add(current.toString());
                current.setLength(0);
                sentences = 0;
            }
        }
        if (!current.isEmpty()) {
            if (current.toString().isBlank() && !groups.isEmpty()) {
                groups.set(groups.size() - 1, groups.getLast() + current);
            } else {
                groups.add(current.toString());
            }
        }
        if (groups.size() < 2) {
            return List.of(TextChunk.text(text));
        }
        var vectors = model.embedAll(List.copyOf(groups));
        if (vectors.size() != groups.size()) {
            throw new IllegalStateException("Missing or extra embeddings");
        }
        var result = new ArrayList<TextChunk>();
        int start = 0;
        int end = 0;
        for (int i = 0; i < groups.size(); i++) {
            end += groups.get(i).length();
            if (i == groups.size() - 1 || cosine(vectors.get(i), vectors.get(i + 1)) < threshold) {
                result.add(TextChunk.builder(text.substring(start, end), ElementType.TEXT)
                        .putMetadata("partOffset", start).build());
                start = end;
            }
        }
        return List.copyOf(result);
    }

    private static double cosine(Embedding a, Embedding b) {
        if (a.dimensions() != b.dimensions()) {
            throw new IllegalStateException("Inconsistent vector dimensions");
        }
        double dot = 0;
        double left = 0;
        double right = 0;
        for (int i = 0; i < a.dimensions(); i++) {
            double x = a.value(i);
            double y = b.value(i);
            dot += x * y;
            left += x * x;
            right += y * y;
        }
        if (left == 0 || right == 0) {
            throw new IllegalStateException("Cannot compare zero vectors");
        }
        return dot / Math.sqrt(left * right);
    }
}
