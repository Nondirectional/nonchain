package io.github.nondirectional.nonchain.document;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.stream.Collectors;

/** Ordered document elements with immutable source information. */
public record ParsedDocument(DocumentMetadata metadata, List<DocumentElement> elements) {
    public ParsedDocument {
        Objects.requireNonNull(metadata, "metadata");
        elements = List.copyOf(elements);
    }

    public static ParsedDocument fromText(String text) {
        Objects.requireNonNull(text, "text");
        var builder = builder(new DocumentMetadata("text", "txt", null, java.util.Map.of()));
        if (!text.isBlank()) {
            builder.addElement(TextElement.builder(text).build());
        }
        return builder.build();
    }

    /** Text projection in element order. Non-textual image data is never converted to a string. */
    public String cleanText() {
        return elements.stream().map(element -> switch (element) {
            case TextElement text -> text.content();
            case HeadingElement heading -> heading.content();
            case TableElement table -> table.markdown();
            case CodeBlockElement code -> code.content();
            case ImageElement ignored -> "";
        }).map(String::strip).filter(s -> !s.isBlank()).collect(Collectors.joining("\n\n"));
    }

    @Override
    public String toString() {
        return "ParsedDocument[elements=" + elements.size() + "]";
    }

    public static Builder builder(DocumentMetadata metadata) {
        return new Builder(metadata);
    }

    public static final class Builder {
        private final DocumentMetadata metadata;
        private final List<DocumentElement> elements = new ArrayList<>();

        private Builder(DocumentMetadata metadata) {
            this.metadata = metadata;
        }

        public Builder elements(List<? extends DocumentElement> values) {
            elements.clear();
            elements.addAll(values);
            return this;
        }

        public Builder addElement(DocumentElement element) {
            elements.add(Objects.requireNonNull(element, "element"));
            return this;
        }

        public ParsedDocument build() {
            return new ParsedDocument(metadata, elements);
        }
    }
}
