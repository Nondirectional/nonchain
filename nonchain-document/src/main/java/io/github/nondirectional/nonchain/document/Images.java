package io.github.nondirectional.nonchain.document;

import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.List;

import javax.imageio.ImageIO;

final class Images {
    private Images() {}

    static void checkSize(double width, double height) throws IOException {
        if (!(width > 0 && height > 0 && Math.ceil(width) * Math.ceil(height) <= 32_000_000)) {
            throw new IOException("Invalid image dimensions or more than 32 million pixels");
        }
    }

    static List<TextElement> recognize(OcrEngine engine, BufferedImage image, int page) throws IOException {
        String text = engine.recognize(image);
        if (text == null) {
            throw new IOException("OCR engine did not return a result");
        }
        return Paragraphs.read(text, page);
    }

    static byte[] png(BufferedImage image) throws IOException {
        var bytes = new ByteArrayOutputStream();
        if (!ImageIO.write(image, "png", bytes)) {
            throw new IOException("PNG writer unavailable");
        }
        return bytes.toByteArray();
    }
}
