package io.github.nondirectional.nonchain.document;

/** Transform only prose and headings. A blank result removes the element. */
abstract class TextContentCleaner implements DocumentCleaner {
    @Override
    public final ParsedDocument clean(ParsedDocument document) {
        var result = ParsedDocument.builder(document.metadata());
        for (var element : document.elements()) {
            if (element instanceof TextElement text) {
                var value = transform(text.content());
                if (!value.isBlank()) {
                    result.addElement(new TextElement(value, text.position(), text.metadata()));
                }
            } else if (element instanceof HeadingElement heading) {
                var value = transform(heading.content());
                if (!value.isBlank()) {
                    result.addElement(new HeadingElement(heading.level(), value, heading.position(), heading.metadata()));
                }
            } else {
                result.addElement(element);
            }
        }
        return result.build();
    }

    abstract String transform(String text);
}
