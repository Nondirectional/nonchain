package io.github.nondirectional.nonchain.examples.model;

import io.github.nondirectional.nonchain.model.OutputParseException;
import io.github.nondirectional.nonchain.model.OutputValidationException;
import io.github.nondirectional.nonchain.model.TokenUsage;
import org.junit.jupiter.api.Test;

import java.util.List;

import static io.github.nondirectional.nonchain.examples.model.ImageStream.Mode.*;
import static org.junit.jupiter.api.Assertions.*;

class ModelExamplesTest {
    @Test
    void joinsOnlyCompleteStreamsAndKeepsUsageOptional() throws Exception {
        var result = ImageStream.run(COMPLETE);
        assertEquals(1, result.sends());
        assertEquals(List.of("蓝", "色"), result.parts());
        var response = result.complete().orElseThrow();
        assertEquals(String.join("", result.parts()), response.text());
        assertEquals(new TokenUsage(72, 2), response.usage().orElseThrow());
        assertTrue(ImageStream.run(NO_USAGE).complete().orElseThrow().usage().isEmpty());
    }

    @Test
    void distinguishesNoDispatchFromPartialOutput() throws Exception {
        var unsupported = ImageStream.run(TEXT_ONLY);
        assertEquals(0, unsupported.sends());
        assertTrue(unsupported.parts().isEmpty());
        assertTrue(unsupported.complete().isEmpty());
        assertEquals("IMAGES", unsupported.failure());
        var interrupted = ImageStream.run(INTERRUPTED);
        assertEquals(1, interrupted.sends());
        assertEquals(List.of("蓝"), interrupted.parts());
        assertTrue(interrupted.complete().isEmpty());
        assertEquals("INTERRUPTED", interrupted.failure());
    }

    @Test
    void mapsRecordsOrDistinguishesInvalidJsonFromWrongFieldType() {
        assertEquals(new StructuredPerson.Person("张三", 28), StructuredPerson.extract(StructuredPerson.VALID));
        assertThrows(OutputParseException.class, () -> StructuredPerson.extract(StructuredPerson.TRUNCATED));
        assertEquals("$.age", assertThrows(OutputValidationException.class,
                () -> StructuredPerson.extract(StructuredPerson.WRONG_TYPE)).path());
    }
}
