package io.github.nondirectional.nonchain.openai;

import com.openai.client.OpenAIClient;
import com.openai.models.embeddings.EmbeddingCreateParams;
import io.github.nondirectional.nonchain.model.AbstractEmbeddingModel;
import io.github.nondirectional.nonchain.model.Embedding;

import java.util.List;

import static io.github.nondirectional.nonchain.openai.ProviderException.sdk;

/** Batch embedding adapter for compatible endpoints, including DashScope compatible mode. */
public final class OpenAICompatibleEmbeddingModel extends AbstractEmbeddingModel implements AutoCloseable {
    private final String model;
    private final Integer dimensions;
    private final OpenAIClients clients;

    public OpenAICompatibleEmbeddingModel(String endpoint, String apiKey, String model, Integer dimensions) {
        validate(model, dimensions);
        this.model = model;
        this.dimensions = dimensions;
        this.clients = OpenAIClients.connect(endpoint, apiKey);
    }

    public OpenAICompatibleEmbeddingModel(OpenAIClient client, String model, Integer dimensions) {
        validate(model, dimensions);
        this.model = model;
        this.dimensions = dimensions;
        this.clients = OpenAIClients.borrow(client);
    }

    private static void validate(String model, Integer dimensions) {
        if (model == null || model.isBlank() || dimensions != null && dimensions < 1) {
            throw new IllegalArgumentException("Expected a model and optional positive dimensions");
        }
    }

    @Override
    protected List<Embedding> doEmbed(List<String> texts, Runnable checkCancellation) {
        var client = clients.client();
        var service = sdk(client::embeddings);
        var builder = EmbeddingCreateParams.builder().model(model).inputOfArrayOfStrings(texts)
                .encodingFormat(EmbeddingCreateParams.EncodingFormat.FLOAT);
        if (dimensions != null) {
            builder.dimensions(dimensions);
        }
        var params = builder.build();
        checkCancellation.run();
        return sdk(() -> {
            var rows = service.create(params).data();
            if (rows.size() != texts.size()) {
                throw ProviderException.protocol();
            }
            var vectors = new Embedding[texts.size()];
            Integer expected = dimensions;
            for (var row : rows) {
                int index = Math.toIntExact(row.index());
                var raw = row.embeddingValue();
                if (index < 0 || index >= vectors.length || vectors[index] != null || !raw.isFloats()) {
                    throw ProviderException.protocol();
                }
                var floats = raw.asFloats();
                if (expected == null) {
                    expected = floats.size();
                }
                if (floats.size() != expected || expected == 0) {
                    throw ProviderException.protocol();
                }
                float[] values = new float[expected];
                for (int i = 0; i < expected; i++) {
                    values[i] = floats.get(i);
                }
                vectors[index] = Embedding.of(values);
            }
            return List.of(vectors);
        });
    }

    @Override
    public void close() {
        clients.close();
    }
}
