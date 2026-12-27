package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;

class OcrEngineTest {
    private static final Duration NORMAL = Duration.ofSeconds(8);
    private final BufferedImage image = new BufferedImage(10, 10, BufferedImage.TYPE_INT_RGB);

    @TempDir
    Path directory;

    @Test
    void utf8OutputIsSeparatedFromDiagnosticsAndFileIsRemoved() throws Exception {
        assertEquals("识别 text", invoke("ok", NORMAL));
        assertClean();
    }

    @Test
    void nonzeroExitInvalidTextAndExcessOutputAreRejected() throws Exception {
        for (String mode : List.of("error", "invalid", "excess")) {
            var failure = assertThrows(IOException.class, () -> invoke(mode, NORMAL));
            assertFalse(failure.toString().contains("private"));
            assertClean();
        }
    }

    @Test
    void timeoutStopsChildAndCleansImage() throws Exception {
        var failure = assertThrows(IOException.class, () -> invoke("sleep", Duration.ofSeconds(2)));
        assertTrue(failure.getMessage().contains("timed out"));
        assertClean();
    }

    @Test
    void interruptionRestoresFlagAndStopsChild() throws Exception {
        var outcome = new AtomicReference<Throwable>();
        var thread = Thread.startVirtualThread(() -> {
            try {
                invoke("sleep", NORMAL);
                outcome.set(new AssertionError("OCR unexpectedly returned"));
            } catch (Throwable failure) {
                outcome.set(Thread.currentThread().isInterrupted() ? failure : new AssertionError("flag lost"));
            }
        });
        try {
            long start = System.nanoTime();
            while (!Files.exists(directory.resolve("ready")) && System.nanoTime() - start < NORMAL.toNanos()) {
                Thread.sleep(10);
            }
            assertTrue(Files.exists(directory.resolve("ready")));
        } finally {
            thread.interrupt();
            thread.join(4000);
        }
        assertFalse(thread.isAlive());
        assertInstanceOf(IOException.class, outcome.get());
        assertClean();
    }

    @Test
    void invalidConfigurationAndMissingExecutablesAreReported() {
        assertThrows(IllegalArgumentException.class, () -> new RapidOcrEngine("python", Double.NaN, NORMAL));
        assertThrows(IllegalArgumentException.class, () -> new RapidOcrEngine("python", 0, Duration.ZERO));
        assertThrows(IllegalArgumentException.class, () -> new TesseractOcrEngine("t", null, "eng", 14, NORMAL));
        assertThrows(IllegalArgumentException.class, () -> new TesseractOcrEngine("t", null, "", 3, NORMAL));
        String missing = directory.resolve("not here").toString();
        assertThrows(IOException.class, () -> new RapidOcrEngine(missing, 0.5, NORMAL).recognize(image));
        assertThrows(IOException.class, () -> new TesseractOcrEngine(missing, null, "eng", 3, NORMAL).recognize(image));
    }

    private String invoke(String mode, Duration timeout) throws IOException {
        String java = ProcessHandle.current().info().command().orElseThrow();
        return OcrProcess.run(image, timeout, file -> List.of(java, "-cp", System.getProperty("java.class.path"),
                Child.class.getName(), mode, file.toString(), directory.toString()));
    }

    private void assertClean() throws IOException {
        assertFalse(Files.exists(Path.of(Files.readString(directory.resolve("image")))));
        long pid = Long.parseLong(Files.readString(directory.resolve("pid")));
        assertTrue(ProcessHandle.of(pid).isEmpty());
    }

    public static final class Child {
        public static void main(String[] args) throws Exception {
            var dir = Path.of(args[2]);
            Files.writeString(dir.resolve("image"), args[1]);
            Files.writeString(dir.resolve("pid"), Long.toString(ProcessHandle.current().pid()));
            Files.writeString(dir.resolve("ready"), "");
            System.err.println("private diagnostics");
            switch (args[0]) {
                case "ok" -> System.out.write("识别 text\n".getBytes(StandardCharsets.UTF_8));
                case "error" -> System.exit(5);
                case "sleep" -> Thread.sleep(60_000);
                case "invalid" -> System.out.write(new byte[]{(byte) 255});
                case "excess" -> System.out.write(new byte[2_000_000]);
                default -> throw new IllegalStateException();
            }
        }
    }
}
