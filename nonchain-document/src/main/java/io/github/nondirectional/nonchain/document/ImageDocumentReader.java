package io.github.nondirectional.nonchain.document;

import java.io.IOException;
import java.util.Locale;

import javax.imageio.ImageIO;
import javax.imageio.stream.MemoryCacheImageInputStream;

/** Preserves the original PNG or JPEG, followed by optional OCR text. */
public final class ImageDocumentReader implements DocumentReader {
    private final OcrEngine engine;

    public ImageDocumentReader() {
        this(null);
    }

    public ImageDocumentReader(OcrEngine engine) {
        this.engine = engine;
    }

    @Override
    public boolean supports(String extension) {
        return "png".equalsIgnoreCase(extension) || "jpg".equalsIgnoreCase(extension) || "jpeg".equalsIgnoreCase(extension);
    }

    @Override
    public ParsedDocument read(DocumentSource source) throws IOException {
        try (var input = new MemoryCacheImageInputStream(source.inputStream())) {
            var decoders = ImageIO.getImageReaders(input);
            if (!decoders.hasNext()) {
                throw new IOException("Unrecognized image");
            }
            var decoder = decoders.next();
            try {
                decoder.setInput(input);
                String format = decoder.getFormatName().toLowerCase(Locale.ROOT);
                if (!supports(format)) {
                    throw new IOException("Expected a PNG or JPEG");
                }
                int width = decoder.getWidth(0);
                int height = decoder.getHeight(0);
                Images.checkSize(width, height);
                var image = decoder.read(0);
                var result = ParsedDocument.builder(source.describe(format).pageCount(1).build());
                result.addElement(ImageElement.builder(source.bytes(), "image/" + format)
                        .fileName(source.fileName()).width(width).height(height)
                        .position(new DocumentPosition(1, null, null)).build());
                if (engine != null) {
                    Images.recognize(engine, image, 1).forEach(result::addElement);
                }
                return result.build();
            } finally {
                decoder.dispose();
            }
        }
    }
}
