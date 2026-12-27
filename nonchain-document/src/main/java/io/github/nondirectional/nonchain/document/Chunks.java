package io.github.nondirectional.nonchain.document;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;

final class Chunks {
    static final Set<String> ORIGIN = Set.of("fileName", "format", "page", "line", "charOffset",
            "elementIndex", "firstElementIndex", "lastElementIndex", "heading", "headingLevel", "headingPath");

    private Chunks() {}

    static List<TextChunk> elements(ParsedDocument document) {
        var result = new ArrayList<TextChunk>();
        int index = 0;
        for (var element : document.elements()) {
            var fields = new LinkedHashMap<>(document.metadata().attributes());
            fields.putAll(element.metadata());
            ORIGIN.forEach(fields::remove);
            fields.remove("oversized");
            fields.remove("partOffset");
            fields.remove("generated");
            fields.remove("segmentOffset");
            fields.remove("parentChunkIndex");
            put(fields, "fileName", document.metadata().fileName());
            put(fields, "format", document.metadata().format());
            fields.put("elementIndex", index++);
            if (element.position() != null) {
                put(fields, "page", element.position().pageNumber());
                put(fields, "line", element.position().lineNumber());
                put(fields, "charOffset", element.position().charOffset());
            }
            String content = switch (element) {
                case TextElement text -> text.content();
                case HeadingElement heading -> heading.content();
                case TableElement table -> table.markdown();
                case CodeBlockElement code -> {
                    put(fields, "language", code.language());
                    yield code.content();
                }
                case ImageElement image -> {
                    put(fields, "imageRef", image.fileName());
                    yield "";
                }
            };
            if (!content.isBlank() || element instanceof ImageElement) {
                fields.put("chunkIndex", result.size());
                var type = element instanceof HeadingElement ? ElementType.TEXT : element.elementType();
                result.add(new TextChunk(content, type, fields));
            }
        }
        return List.copyOf(result);
    }

    private static void put(Map<String, Object> fields, String key, Object value) {
        if (value != null) {
            fields.put(key, value);
        }
    }
}
