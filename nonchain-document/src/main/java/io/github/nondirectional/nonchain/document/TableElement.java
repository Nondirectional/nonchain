package io.github.nondirectional.nonchain.document;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

public record TableElement(List<String> headers, List<List<String>> rows, DocumentPosition position,
                           Map<String, Object> metadata) implements DocumentElement {
    public TableElement {
        headers = List.copyOf(headers);
        rows = rows.stream().map(List::copyOf).toList();
        metadata = Metadata.copy(metadata);
    }

    @Override
    public ElementType elementType() {
        return ElementType.TABLE;
    }

    String markdown() {
        if (headers.isEmpty() && rows.isEmpty()) {
            return "";
        }
        var head = headers.isEmpty() ? rows.getFirst() : headers;
        var body = headers.isEmpty() ? rows.subList(1, rows.size()) : rows;
        var lines = new ArrayList<String>();
        lines.add(line(head));
        lines.add(line(Collections.nCopies(head.size(), "---")));
        body.forEach(row -> lines.add(line(row)));
        return String.join("\n", lines);
    }

    private static String line(List<String> cells) {
        return cells.stream().map(s -> s.replace("\\", "\\\\").replace("|", "\\|")
                .replaceAll("\\R", "<br>")).collect(Collectors.joining(" | ", "| ", " |"));
    }

    @Override
    public String toString() {
        return "TableElement[position=" + position + ", rows=" + rows.size() + "]";
    }

    public static Builder builder() {
        return new Builder();
    }

    public static final class Builder extends DocumentElement.Builder<Builder> {
        private final List<String> headers = new ArrayList<>();
        private final List<List<String>> rows = new ArrayList<>();

        private Builder() {}

        @Override
        Builder self() {
            return this;
        }

        public Builder headers(List<String> values) {
            headers.clear();
            headers.addAll(values);
            return this;
        }

        public Builder addHeader(String value) {
            headers.add(value);
            return this;
        }

        public Builder rows(List<List<String>> values) {
            rows.clear();
            values.forEach(this::addRow);
            return this;
        }

        public Builder addRow(List<String> row) {
            rows.add(List.copyOf(row));
            return this;
        }

        public TableElement build() {
            return new TableElement(headers, rows, position, metadata);
        }
    }
}
