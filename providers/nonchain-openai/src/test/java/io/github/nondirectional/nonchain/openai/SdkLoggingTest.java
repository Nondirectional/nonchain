package io.github.nondirectional.nonchain.openai;

import io.github.nondirectional.nonchain.model.ModelRequest;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.concurrent.TimeUnit;

import static org.junit.jupiter.api.Assertions.*;

class SdkLoggingTest {
    @Test
    void ambientDebugLoggingDoesNotExposePrivateBodies(@TempDir Path directory) throws Exception {
        // A separate process supplies a real environment variable without replacing the test JVM's stderr.
        var log = directory.resolve("output.txt");
        var builder = new ProcessBuilder(Path.of(System.getProperty("java.home"), "bin", "java").toString(),
                "-cp", System.getProperty("surefire.test.class.path", System.getProperty("java.class.path")),
                SdkLoggingTest.class.getName());
        builder.environment().put("OPENAI_LOG", "debug");
        var child = builder.redirectErrorStream(true).redirectOutput(log.toFile()).start();
        try {
            assertTrue(child.waitFor(30, TimeUnit.SECONDS));
            assertEquals(0, child.exitValue());
            assertFalse(Files.readString(log).contains("private-marker"));
        } finally {
            child.destroyForcibly();
        }
    }

    public static void main(String[] args) throws IOException {
        assertEquals("debug", System.getenv("OPENAI_LOG"));
        try (var server = new LocalEndpoint();
             var model = OpenAICompatibleModel.builder().model("m").endpoint(server.baseUrl()).build()) {
            var input = ModelRequest.user("private-marker-input").toBuilder().privateContext(true).build();
            server.json(ProviderRequestTest.ANSWER.replace("\"4\"", "\"private-marker-sync\""));
            server.stream(ProviderRequestTest.CHUNK.replace("\"4\"", "\"private-marker-stream\""));
            server.json(401, "{\"error\":{\"message\":\"private-marker-error\"}}");
            assertEquals("private-marker-sync", model.generate(input).text());
            assertEquals("private-marker-stream", model.stream(input, ignored -> {}).text());
            assertEquals(ProviderException.Kind.AUTHENTICATION,
                    assertThrows(ProviderException.class, () -> model.generate(input)).kind());
            assertEquals(3, server.requests().size());
        }
    }
}
