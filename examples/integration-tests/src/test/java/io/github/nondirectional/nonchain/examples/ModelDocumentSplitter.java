package io.github.nondirectional.nonchain.examples;

import io.github.nondirectional.nonchain.document.DocumentSplitter;
import io.github.nondirectional.nonchain.document.ElementType;
import io.github.nondirectional.nonchain.document.ParsedDocument;
import io.github.nondirectional.nonchain.document.RecursiveCharacterSplitter;
import io.github.nondirectional.nonchain.document.TextChunk;
import io.github.nondirectional.nonchain.model.ChatModel;
import io.github.nondirectional.nonchain.model.Message;
import io.github.nondirectional.nonchain.model.ModelRequest;
import io.github.nondirectional.nonchain.model.OutputParseException;
import io.github.nondirectional.nonchain.model.OutputValidationException;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;

/** Application-side example. Generated text may differ from the input, so only its source segment is located. */
final class ModelDocumentSplitter implements DocumentSplitter {
    public record Part(String content, String title) {}
    public record Sections(List<Part> chunks) {}

    private final ChatModel model;
    private final int target;
    private final String prompt;
    private final DocumentSplitter segments;
    private final DocumentSplitter fallback;

    ModelDocumentSplitter(ChatModel model, int target, int segment) {
        this(model, target, segment, "将原文按主题分段，保留事实和顺序。每段约 TARGET_SIZE 字，附简短标题。");
    }

    ModelDocumentSplitter(ChatModel model, int target, int segment, String template) {
        this.model = Objects.requireNonNull(model);
        if (target <= 0 || segment < target || template.isBlank()) {
            throw new IllegalArgumentException("Invalid prompt or segment size");
        }
        this.target = target;
        prompt = template.replace("TARGET_SIZE", Integer.toString(target));
        segments = RecursiveCharacterSplitter.builder().chunkSize(segment).chunkOverlap(0).build();
        fallback = RecursiveCharacterSplitter.builder().chunkSize(target).chunkOverlap(0).build();
    }

    @Override
    public boolean oversized(TextChunk chunk) {
        return chunk.elementType() != ElementType.IMAGE && chunk.content().codePointCount(0, chunk.content().length()) > target;
    }

    @Override
    public List<TextChunk> split(ParsedDocument document) {
        var output = new ArrayList<TextChunk>();
        for (var segment : segments.split(document)) {
            if (segment.elementType() != ElementType.TEXT) {
                var chunk = TextChunk.builder(segment.content(), segment.elementType()).metadata(segment.metadata())
                        .putMetadata("chunkIndex", output.size());
                if (oversized(segment)) {
                    chunk.putMetadata("oversized", true);
                }
                output.add(chunk.build());
                continue;
            }
            var fields = new LinkedHashMap<>(segment.metadata());
            int base = (int) fields.remove("partOffset");
            fields.put("segmentOffset", base);
            fields.remove("title");
            fields.remove("generated");
            var generated = generate(segment.content());
            if (generated.isEmpty()) {
                for (var part : fallback.split(segment.content())) {
                    output.add(TextChunk.builder(part.content(), ElementType.TEXT).metadata(fields)
                            .putMetadata("partOffset", base + (int) part.metadata().get("partOffset"))
                            .putMetadata("chunkIndex", output.size()).build());
                }
            } else {
                for (var part : generated) {
                    output.add(TextChunk.builder(part.content(), ElementType.TEXT).metadata(fields)
                            .putMetadata("title", part.title()).putMetadata("generated", true)
                            .putMetadata("chunkIndex", output.size()).build());
                }
            }
        }
        return List.copyOf(output);
    }

    private List<Part> generate(String content) {
        var request = ModelRequest.builder().messages(List.of(Message.system(prompt), Message.user(content))).build();
        for (int attempt = 0; attempt < 3; attempt++) {
            try {
                var parts = model.generate(request, Sections.class).chunks();
                if (!parts.isEmpty() && parts.stream().noneMatch(p -> p.content().isBlank() || p.title().isBlank())) {
                    return parts;
                }
            } catch (OutputParseException | OutputValidationException recoverable) {
                // Only malformed or unusable output is retried. Provider errors and cancellation propagate.
            }
        }
        return List.of();
    }
}
