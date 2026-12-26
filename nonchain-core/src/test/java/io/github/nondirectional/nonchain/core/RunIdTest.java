package io.github.nondirectional.nonchain.core;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class RunIdTest {
    @Test
    void independentExecutionsHaveOpaqueRoundTrippableIdentifiers() {
        var first = RunId.create();
        assertNotEquals(first, RunId.create());
        assertEquals(first, RunId.parse(first.toString()));
        assertThrows(IllegalArgumentException.class, () -> RunId.parse("1-1-1-1-1"));
        var input = "secret".repeat(6);
        var invalid = assertThrows(IllegalArgumentException.class, () -> RunId.parse(input));
        assertFalse(invalid.toString().contains("secret"));
        assertNull(invalid.getCause());
    }
}
