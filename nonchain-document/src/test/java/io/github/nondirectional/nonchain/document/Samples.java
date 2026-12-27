package io.github.nondirectional.nonchain.document;

import java.io.IOException;
import java.util.Map;
import java.util.Objects;

final class Samples {
    private Samples() {}

    static DocumentSource source(String name) throws IOException {
        try (var stream = Objects.requireNonNull(Samples.class.getResourceAsStream("/document/" + name))) {
            return DocumentSource.of(stream.readAllBytes(), name, Map.of("version", "v1"));
        }
    }
}
