package io.github.nondirectional.nonchain.document;

import java.util.Objects;

public final class ImageStrategyCleaner implements DocumentCleaner {
    public enum ImageStrategy { KEEP, REMOVE }

    private final ImageStrategy strategy;

    public ImageStrategyCleaner() {
        this(ImageStrategy.KEEP);
    }

    public ImageStrategyCleaner(ImageStrategy strategy) {
        if (strategy == null) {
            throw new IllegalArgumentException("Missing image strategy");
        }
        this.strategy = strategy;
    }

    @Override
    public ParsedDocument clean(ParsedDocument document) {
        Objects.requireNonNull(document, "document");
        if (strategy == ImageStrategy.KEEP) {
            return document;
        }
        return new ParsedDocument(document.metadata(),
                document.elements().stream().filter(e -> !(e instanceof ImageElement)).toList());
    }
}
