package io.github.nondirectional.nonchain.examples.openai;

import io.github.nondirectional.nonchain.openai.ProviderException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class OpenAIExamplesTest {
    @Test
    void sendsOnceAndHidesRejectedCredentials() throws Exception {
        var demo = MinimalChat.run();
        assertEquals("4", demo.answer());
        assertEquals(1, demo.accepted());
        assertEquals(1, demo.rejected());
        assertEquals(ProviderException.Kind.AUTHENTICATION, demo.error().kind());
        assertEquals(401, demo.error().httpStatus().orElseThrow());
        assertFalse(demo.error().toString().contains("demo-denied"));
        assertNull(demo.error().getCause());
        assertEquals(0, demo.error().getSuppressed().length);
    }
}
