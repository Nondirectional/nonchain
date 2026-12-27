package io.github.nondirectional.nonchain.elasticsearch;

import java.io.Serial;

/** A backend failure. Diagnostics intentionally omit the endpoint, payload, headers and server message. */
public final class ElasticsearchException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public enum Reason { TIMEOUT, TRANSPORT, HTTP_STATUS, INVALID_RESPONSE }

    private final Reason reason;

    private ElasticsearchException(Reason reason, String message) {
        super(message);
        this.reason = reason;
    }

    public Reason reason() {
        return reason;
    }

    static ElasticsearchException timeout() {
        return new ElasticsearchException(Reason.TIMEOUT, "Elasticsearch request timed out");
    }

    static ElasticsearchException transport() {
        return new ElasticsearchException(Reason.TRANSPORT, "Elasticsearch transport failed");
    }

    static ElasticsearchException status(int code) {
        if (code == 408 || code == 504) {
            return timeout();
        }
        return new ElasticsearchException(Reason.HTTP_STATUS, "Elasticsearch HTTP status " + code);
    }

    static ElasticsearchException malformed() {
        return new ElasticsearchException(Reason.INVALID_RESPONSE, "Incomplete or inconsistent Elasticsearch response");
    }

    static void require(boolean condition) {
        if (!condition) {
            throw malformed();
        }
    }
}
