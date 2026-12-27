package io.github.nondirectional.nonchain.examples.model;

import io.github.nondirectional.nonchain.model.*;

import javax.imageio.ImageIO;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.function.Consumer;

import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.IMAGES;
import static io.github.nondirectional.nonchain.model.ModelCapabilities.Feature.STREAMING;

public final class ImageStream {
    private ImageStream() {}

    enum Mode { COMPLETE, NO_USAGE, TEXT_ONLY, INTERRUPTED }

    record Result(List<String> parts, Optional<ModelResponse> complete, String failure, int sends) {
        Result {
            parts = List.copyOf(parts);
        }
    }

    static Result run(Mode mode) throws IOException {
        var model = new LocalVision(mode);
        var request = ModelRequest.builder().messages(List.of(Message.user(
                new TextPart("方块是什么颜色？"), ImagePart.of("image/png", blueSquare()))))
                .maxOutputTokens(32).build();
        var parts = new ArrayList<String>();
        try {
            var response = model.stream(request, delta -> {
                if (delta instanceof ModelDelta.Text text) parts.add(text.value());
            });
            return new Result(parts, Optional.of(response), "", model.sends);
        } catch (UnsupportedCapabilityException error) {
            return new Result(parts, Optional.empty(), error.feature().name(), model.sends);
        } catch (UncheckedIOException error) {
            if (!(error.getCause() instanceof EOFException)) throw error;
            return new Result(parts, Optional.empty(), "INTERRUPTED", model.sends);
        }
    }

    private static byte[] blueSquare() throws IOException {
        var image = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, 0x0000ff);
        var bytes = new ByteArrayOutputStream();
        ImageIO.write(image, "png", bytes);
        return bytes.toByteArray();
    }

    private static final class LocalVision extends AbstractChatModel {
        private final Mode mode;
        private int sends;

        LocalVision(Mode mode) {
            super(new ModelConfig("vision", mode == Mode.TEXT_ONLY
                    ? ModelCapabilities.unknown(STREAMING) : ModelCapabilities.unknown(STREAMING, IMAGES)));
            this.mode = mode;
        }

        @Override
        protected ModelResponse doGenerate(ModelRequest request) {
            return doStream(request, ignored -> {});
        }

        @Override
        protected ModelResponse doStream(ModelRequest request, Consumer<ModelDelta> consumer) {
            request.throwIfCancelled();
            sends++;
            var image = (ImagePart) request.messages().getFirst().parts().getLast();
            try {
                var pixel = ImageIO.read(new ByteArrayInputStream(image.bytes())).getRGB(0, 0);
                if (pixel != 0xff0000ff) throw new IllegalArgumentException("Expected a blue square");
            } catch (IOException error) {
                throw new UncheckedIOException(error);
            }
            consumer.accept(new ModelDelta.Text("蓝"));
            if (mode == Mode.INTERRUPTED) throw new UncheckedIOException(new EOFException());
            consumer.accept(new ModelDelta.Text("色"));
            var response = ModelResponse.text("蓝色");
            return mode == Mode.NO_USAGE ? response : response.withUsage(new TokenUsage(72, 2));
        }
    }

    public static void main(String[] args) throws IOException {
        for (Mode mode : Mode.values()) {
            var result = run(mode);
            System.out.println(mode + " " + result.parts() + " " + result.complete()
                    .map(response -> response.text() + " " + response.usage()).orElse(result.failure()));
        }
    }
}
