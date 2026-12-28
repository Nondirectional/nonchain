package io.github.nondirectional.nonchain.document;

import java.awt.image.BufferedImage;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.function.Function;

/** Executes a trusted local OCR binary. Diagnostics and document contents never enter exception messages. */
final class OcrProcess {
    private static final int MAX_OUTPUT = 1_048_576;

    private OcrProcess() {}

    static void validate(String executable, Duration timeout) {
        if (executable.isBlank() || !timeout.isPositive() || timeout.compareTo(Duration.ofNanos(Long.MAX_VALUE)) > 0) {
            throw new IllegalArgumentException("Invalid executable or timeout");
        }
    }

    static String run(BufferedImage image, Duration timeout, Function<Path, List<String>> command) throws IOException {
        Images.checkSize(image.getWidth(), image.getHeight());
        var file = Files.createTempFile("nonchain-ocr-", ".png");
        try {
            Files.write(file, Images.png(image));
            var process = new ProcessBuilder(command.apply(file.toAbsolutePath()))
                    .redirectError(ProcessBuilder.Redirect.DISCARD).start();
            return readAndStop(process, timeout);
        } finally {
            Files.deleteIfExists(file);
        }
    }

    static String readAndStop(Process process, Duration timeout) throws IOException {
        try (var cleanup = new Cleanup(process)) {
            return read(process, timeout.toNanos());
        }
    }

    private record Cleanup(Process process) implements AutoCloseable {
        @Override
        public void close() throws IOException {
            stop(process);
        }
    }

    private static String read(Process process, long nanos) throws IOException {
        long start = System.nanoTime();
        process.getOutputStream().close();
        var output = new FutureTask<>(() -> {
            try (var stream = process.getInputStream()) {
                return stream.readNBytes(MAX_OUTPUT + 1);
            }
        });
        Thread.startVirtualThread(output);
        try {
            byte[] bytes = output.get(nanos, TimeUnit.NANOSECONDS);
            if (bytes.length > MAX_OUTPUT) {
                throw new IOException("OCR output exceeds 1 MiB");
            }
            long left = nanos - (System.nanoTime() - start);
            if (left <= 0 || !process.waitFor(left, TimeUnit.NANOSECONDS)) {
                throw new TimeoutException();
            }
            if (process.exitValue() != 0) {
                throw new IOException("OCR exited with status " + process.exitValue());
            }
            return StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString().strip();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new IOException("OCR interrupted", interrupted);
        } catch (ExecutionException error) {
            throw new IOException("Cannot read OCR output", error.getCause());
        } catch (TimeoutException timeout) {
            throw new IOException("OCR timed out", timeout);
        } finally {
            output.cancel(true);
        }
    }

    private static void stop(Process process) throws IOException {
        if (!process.isAlive()) {
            return;
        }
        boolean interrupted = Thread.interrupted();
        try {
            process.descendants().forEach(ProcessHandle::destroyForcibly);
            process.destroyForcibly();
            if (!process.waitFor(2, TimeUnit.SECONDS)) {
                throw new IOException("OCR process did not terminate");
            }
        } catch (InterruptedException again) {
            interrupted = true;
        } finally {
            if (interrupted) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
