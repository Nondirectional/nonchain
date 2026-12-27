package io.github.nondirectional.nonchain.document;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Set;

/** Keeps section paths on all chunks, including code, tables and images. */
public final class HeaderDocumentSplitter implements DocumentSplitter {
    private final Set<Integer> levels;
    private final boolean includeHeadings;

    public HeaderDocumentSplitter(List<Integer> levels) {
        this(levels, true);
    }

    public HeaderDocumentSplitter(List<Integer> levels, boolean includeHeadings) {
        this.levels = Set.copyOf(levels);
        if (this.levels.isEmpty() || this.levels.stream().anyMatch(i -> i < 1 || i > 6)) {
            throw new IllegalArgumentException("Select heading levels from 1 to 6");
        }
        this.includeHeadings = includeHeadings;
    }

    @Override
    public List<TextChunk> split(ParsedDocument document) {
        var result = new ArrayList<TextChunk>();
        var path = new ArrayList<HeadingElement>();
        var parts = Chunks.elements(document);
        for (int i = 0; i < parts.size(); i++) {
            var part = parts.get(i);
            var element = document.elements().get((int) part.metadata().get("elementIndex"));
            if (element instanceof HeadingElement heading) {
                while (!path.isEmpty() && path.getLast().level() >= heading.level()) {
                    path.removeLast();
                }
                if (levels.contains(heading.level())) {
                    path.add(heading);
                    if (!includeHeadings) {
                        continue;
                    }
                }
            }
            var fields = new LinkedHashMap<>(part.metadata());
            if (!path.isEmpty()) {
                fields.put("heading", path.getLast().content());
                fields.put("headingLevel", path.getLast().level());
            }
            fields.put("headingPath", path.stream().map(HeadingElement::content).toList());
            fields.put("chunkIndex", result.size());
            var content = new StringBuilder(part.content());
            // Combine unlocated prose within a section. Keep each known source coordinate intact.
            if (element.position() == null && part.elementType() == ElementType.TEXT) {
                int first = i;
                while (i + 1 < parts.size()) {
                    var next = parts.get(i + 1);
                    var source = document.elements().get((int) next.metadata().get("elementIndex"));
                    if (!(source instanceof TextElement) || source.position() != null
                            || !source.metadata().equals(element.metadata())) {
                        break;
                    }
                    content.append('\n').append(next.content());
                    i++;
                }
                if (i > first) {
                    fields.put("firstElementIndex", fields.remove("elementIndex"));
                    fields.put("lastElementIndex", parts.get(i).metadata().get("elementIndex"));
                }
            }
            result.add(new TextChunk(content.toString(), part.elementType(), fields));
        }
        return List.copyOf(result);
    }
}
