package io.github.nondirectional.nonchain.openai;

import com.openai.errors.OpenAIIoException;
import com.openai.errors.OpenAIServiceException;

import java.io.Serial;
import java.util.OptionalInt;
import java.util.function.Supplier;

/** A public error category. No raw body, credentials, suppressed errors or SDK cause escape. */
public final class ProviderException extends RuntimeException {
    @Serial
    private static final long serialVersionUID = 1L;

    public enum Kind { AUTHENTICATION, RATE_LIMIT, HTTP, TRANSPORT, PROTOCOL }

    private final Kind kind;
    private final int status;

    private ProviderException(Kind kind, int status) {
        super("Provider request failed: " + kind + (status == 0 ? "" : " (HTTP " + status + ")"),
                null, false, true);
        this.kind = kind;
        this.status = status;
    }

    public Kind kind() {
        return kind;
    }

    public OptionalInt httpStatus() {
        return status == 0 ? OptionalInt.empty() : OptionalInt.of(status);
    }

    static ProviderException http(int status) {
        return new ProviderException(switch (status) {
            case 401, 403 -> Kind.AUTHENTICATION;
            case 429 -> Kind.RATE_LIMIT;
            default -> Kind.HTTP;
        }, status);
    }

    static ProviderException protocol() {
        return new ProviderException(Kind.PROTOCOL, 0);
    }

    static ProviderException transport() {
        return new ProviderException(Kind.TRANSPORT, 0);
    }

    /** Keep caller callbacks and cancellation checks outside this SDK boundary. */
    static <T> T sdk(Supplier<T> operation) {
        try {
            return operation.get();
        } catch (ProviderException failure) {
            throw failure;
        } catch (OpenAIServiceException failure) {
            throw http(failure.statusCode());
        } catch (OpenAIIoException failure) {
            throw transport();
        } catch (RuntimeException failure) {
            throw protocol();
        }
    }
}
