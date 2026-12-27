package io.github.nondirectional.nonchain.document;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.StandardCharsets;
import java.nio.ByteBuffer;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;

/** Reusable in-memory input. The caller controls permitted paths and the size of each source. */
public final class DocumentSource {
    private final byte[] data;
    private final String fileName;
    private final Map<String, Object> metadata;

    private DocumentSource(byte[] bytes, String fileName, Map<String, ?> metadata) {
        this.data = Objects.requireNonNull(bytes, "bytes");
        if (fileName.isBlank()) {
            throw new IllegalArgumentException("Missing file name");
        }
        this.fileName = fileName;
        this.metadata = Metadata.copy(metadata);
    }

    public static DocumentSource of(byte[] bytes, String fileName) {
        return of(bytes, fileName, Map.of());
    }

    public static DocumentSource of(byte[] bytes, String fileName, Map<String, ?> metadata) {
        return new DocumentSource(bytes.clone(), fileName, metadata);
    }

    public static DocumentSource read(Path path) throws IOException {
        return new DocumentSource(Files.readAllBytes(path), path.getFileName().toString(), Map.of());
    }

    public String fileName() {
        return fileName;
    }

    public Map<String, Object> metadata() {
        return metadata;
    }

    public String extension() {
        int dot = fileName.lastIndexOf('.');
        return dot < 0 ? "" : fileName.substring(dot + 1).toLowerCase(Locale.ROOT);
    }

    public byte[] bytes() {
        return data.clone();
    }

    public InputStream inputStream() {
        return new ByteArrayInputStream(bytes());
    }

    String utf8() throws CharacterCodingException {
        return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(data)).toString();
    }

    DocumentMetadata.Builder describe(String format) {
        return DocumentMetadata.builder().fileName(fileName).format(format).attributes(metadata);
    }
}
