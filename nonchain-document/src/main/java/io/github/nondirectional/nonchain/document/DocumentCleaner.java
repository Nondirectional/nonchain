package io.github.nondirectional.nonchain.document;

/** Stateless transformation of a parsed document. */
@FunctionalInterface
public interface DocumentCleaner {
    ParsedDocument clean(ParsedDocument document);
}
