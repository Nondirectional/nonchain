package io.github.nondirectional.nonchain.document;

import java.awt.image.BufferedImage;
import java.io.IOException;

/** Returns recognized text, or an empty string for a blank image. Throw on failure. */
@FunctionalInterface
public interface OcrEngine {
    String recognize(BufferedImage image) throws IOException;
}
