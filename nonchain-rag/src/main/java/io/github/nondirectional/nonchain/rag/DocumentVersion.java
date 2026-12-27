package io.github.nondirectional.nonchain.rag;

import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.List;
import java.util.Objects;

/** Identifies one immutable revision, including the host-authorized scope. */
public record DocumentVersion(KnowledgeScope scope, String documentId, String version) {
    public DocumentVersion {
        Objects.requireNonNull(scope, "scope");
        RagValues.requireText(documentId, "documentId");
        RagValues.requireText(version, "version");
    }

    /** Stable, bounded storage identifier. Check the original key on every read. */
    public String id() {
        try {
            var digest = MessageDigest.getInstance("SHA-256");
            for (String part : List.of(scope.tenantId(), scope.knowledgeBaseId(), documentId, version)) {
                byte[] bytes = part.getBytes(StandardCharsets.UTF_8);
                digest.update(ByteBuffer.allocate(Integer.BYTES).putInt(bytes.length).array());
                digest.update(bytes);
            }
            return HexFormat.of().formatHex(digest.digest());
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException(impossible);
        }
    }

    @Override
    public String toString() {
        return "DocumentVersion[redacted]";
    }
}
