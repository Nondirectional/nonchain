package io.github.nondirectional.nonchain.document;

import java.io.IOException;

/** Reads an in-memory document without fetching external references. */
public interface DocumentReader {
    boolean supports(String extension);

    ParsedDocument read(DocumentSource source) throws IOException;
}
