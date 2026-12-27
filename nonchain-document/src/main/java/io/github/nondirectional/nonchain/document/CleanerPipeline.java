package io.github.nondirectional.nonchain.document;

import java.util.List;
import java.util.Objects;

/** Applies the selected operations in order, including an empty identity pipeline. */
public record CleanerPipeline(List<DocumentCleaner> cleaners) implements DocumentCleaner {
    public CleanerPipeline {
        cleaners = List.copyOf(cleaners);
    }

    public static CleanerPipeline of(DocumentCleaner... cleaners) {
        return new CleanerPipeline(List.of(cleaners));
    }

    public static CleanerPipeline of(List<DocumentCleaner> cleaners) {
        return new CleanerPipeline(cleaners);
    }

    @Override
    public ParsedDocument clean(ParsedDocument document) {
        var current = Objects.requireNonNull(document, "document");
        for (var cleaner : cleaners) {
            current = Objects.requireNonNull(cleaner.clean(current), "cleaner result");
        }
        return current;
    }
}
