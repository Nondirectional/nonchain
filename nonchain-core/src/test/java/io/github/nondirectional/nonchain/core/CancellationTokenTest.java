package io.github.nondirectional.nonchain.core;

import org.junit.jupiter.api.Test;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicBoolean;

import static org.junit.jupiter.api.Assertions.*;

class CancellationTokenTest {
    @Test
    void readsTheOwnerSignalOnEveryCheck() {
        var cancelled = new AtomicBoolean();
        CancellationToken token = cancelled::get;
        token.throwIfCancelled();
        cancelled.set(true);
        assertTrue(token.isCancelled());
        assertThrows(CancellationException.class, token::throwIfCancelled);
        assertDoesNotThrow(CancellationToken.NONE::throwIfCancelled);
    }
}
