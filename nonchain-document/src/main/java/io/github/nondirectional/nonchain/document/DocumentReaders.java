package io.github.nondirectional.nonchain.document;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;

/** Explicit registry in selection order. Construct only the format readers available to the application. */
public final class DocumentReaders {
    private final List<DocumentReader> readers;

    private DocumentReaders(List<DocumentReader> readers) {
        this.readers = readers;
    }

    public static DocumentReaders of(DocumentReader... readers) {
        return new DocumentReaders(List.of(readers));
    }

    public ParsedDocument read(DocumentSource source) throws IOException {
        for (var reader : readers) {
            if (reader.supports(source.extension())) {
                return reader.read(source);
            }
        }
        throw new IllegalArgumentException("No reader for document extension");
    }

    public ParsedDocument read(Path path) throws IOException {
        return read(DocumentSource.read(path));
    }
}
