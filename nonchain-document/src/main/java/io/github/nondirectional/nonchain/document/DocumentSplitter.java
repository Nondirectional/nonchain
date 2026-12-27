package io.github.nondirectional.nonchain.document;

import java.util.List;

/** Splits a document in source order. Chunk indices are zero based. */
@FunctionalInterface
public interface DocumentSplitter {
    List<TextChunk> split(ParsedDocument document);

    /** Check an indivisible chunk against this splitter's budget without invoking a model. */
    default boolean oversized(TextChunk chunk) {
        return false;
    }

    default List<TextChunk> split(String text) {
        return split(ParsedDocument.fromText(text));
    }

    /** Project each element separately. Headings become text, other structural elements are atomic. */
    static DocumentSplitter elements() {
        return Chunks::elements;
    }
}
