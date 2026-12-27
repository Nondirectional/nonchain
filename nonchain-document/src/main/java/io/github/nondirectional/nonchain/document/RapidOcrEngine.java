package io.github.nondirectional.nonchain.document;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.time.Duration;
import java.util.List;

/** Uses a local Python interpreter with RapidOCR and model files already installed. */
public final class RapidOcrEngine implements OcrEngine {
    private static final String SCRIPT = """
            import logging, sys
            logging.disable(logging.CRITICAL)
            from rapidocr import RapidOCR
            engine = RapidOCR(params={"Global.text_score": float(sys.argv[1])})
            result = engine(sys.argv[2])
            sys.stdout.buffer.write("\\n".join(result.txts or ()).encode("utf-8"))
            """;
    private final String python;
    private final double score;
    private final Duration timeout;

    public RapidOcrEngine() {
        this("python3", 0.5, Duration.ofMinutes(2));
    }

    public RapidOcrEngine(String python, double score, Duration timeout) {
        OcrProcess.validate(python, timeout);
        if (!(score >= 0 && score <= 1)) {
            throw new IllegalArgumentException("Text score must be in [0, 1]");
        }
        this.python = python;
        this.score = score;
        this.timeout = timeout;
    }

    @Override
    public String recognize(BufferedImage image) throws IOException {
        return OcrProcess.run(image, timeout, file -> List.of(
                python, "-I", "-c", SCRIPT, Double.toString(score), file.toString()));
    }
}
