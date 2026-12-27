package io.github.nondirectional.nonchain.document;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.file.Path;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

/** Uses a local Tesseract installation. The data directory and page segmentation mode are optional. */
public final class TesseractOcrEngine implements OcrEngine {
    private final String executable;
    private final Path data;
    private final String languages;
    private final Integer mode;
    private final Duration timeout;

    public TesseractOcrEngine() {
        this("tesseract", null, "chi_sim", null, Duration.ofMinutes(2));
    }

    public TesseractOcrEngine(String executable, Path data, String languages, Integer mode, Duration timeout) {
        OcrProcess.validate(executable, timeout);
        if (languages.isBlank() || mode != null && (mode < 0 || mode > 13)) {
            throw new IllegalArgumentException("Invalid OCR languages or page segmentation mode");
        }
        this.executable = executable;
        this.data = data;
        this.languages = languages;
        this.mode = mode;
        this.timeout = timeout;
    }

    @Override
    public String recognize(BufferedImage image) throws IOException {
        return OcrProcess.run(image, timeout, file -> {
            var args = new ArrayList<>(List.of(executable, file.toString(), "stdout", "-l", languages));
            if (data != null) {
                args.addAll(List.of("--tessdata-dir", data.toString()));
            }
            if (mode != null) {
                args.addAll(List.of("--psm", mode.toString()));
            }
            return args;
        });
    }
}
