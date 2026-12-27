package io.github.nondirectional.nonchain.document;

import java.io.IOException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.*;

class ImageDocumentReaderTest {
    @Test
    void originalBytesSurviveWithAndWithoutRecognition() throws Exception {
        var source = Samples.source("sample.png");
        var document = new ImageDocumentReader().read(source);
        assertEquals(1, document.elements().size());
        var image = assertInstanceOf(ImageElement.class, document.elements().getFirst());
        assertArrayEquals(source.bytes(), image.data());
        assertEquals(811, image.width());
        assertEquals(963, image.height());
        assertEquals("image/png", image.mimeType());
        assertEquals("", document.cleanText());
        var recognized = new ImageDocumentReader(img -> "line 1\n\nline 3").read(source);
        assertEquals("line 1\n\nline 3", recognized.cleanText());
        assertEquals(3, recognized.elements().getLast().position().lineNumber());
        assertInstanceOf(ImageElement.class, recognized.elements().getFirst());
        assertEquals("v1", recognized.metadata().attributes().get("version"));
    }

    @Test
    void invalidImageAndMissingOcrResultAreErrors() throws Exception {
        var source = Samples.source("sample.png");
        assertThrows(IOException.class, () -> new ImageDocumentReader().read(DocumentSource.of(new byte[42], "bad.jpg")));
        assertThrows(IOException.class, () -> new ImageDocumentReader(img -> null).read(source));
    }
}
