package io.github.nondirectional.nonchain.document;

/** Convert non-empty tables to Markdown while preserving source coordinates. */
public final class TableSerializer implements DocumentCleaner {
    public static String serialize(TableElement table) {
        return table.markdown();
    }

    @Override
    public ParsedDocument clean(ParsedDocument document) {
        var result = ParsedDocument.builder(document.metadata());
        for (var element : document.elements()) {
            if (element instanceof TableElement table) {
                var text = serialize(table);
                if (!text.isBlank()) {
                    result.addElement(new TextElement(text, table.position(), table.metadata()));
                }
            } else {
                result.addElement(element);
            }
        }
        return result.build();
    }
}
