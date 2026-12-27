package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class CleanerPipelineTest {

    private final DocumentMetadata metadata = DocumentMetadata.builder()
            .fileName("test.txt")
            .format("txt")
            .build();

    @Test
    void emptyPipeline_returnsOriginalDocument() {
        ParsedDocument doc = ParsedDocument.builder(metadata)
                .addElement(TextElement.builder("hello").build())
                .build();

        CleanerPipeline pipeline = CleanerPipeline.of();
        ParsedDocument result = pipeline.clean(doc);

        assertEquals(1, result.elements().size());
        assertEquals("hello", ((TextElement) result.elements().get(0)).content());
    }

    @Test
    void singleCleaner_appliesOnce() {
        ParsedDocument doc = ParsedDocument.builder(metadata)
                .addElement(TextElement.builder("  hello   world  ").build())
                .build();

        CleanerPipeline pipeline = CleanerPipeline.of(new WhitespaceNormalizer());
        ParsedDocument result = pipeline.clean(doc);

        assertEquals(1, result.elements().size());
        assertEquals("hello world", ((TextElement) result.elements().get(0)).content());
    }

    @Test
    void multipleCleaners_appliedInOrder() {
        ParsedDocument doc = ParsedDocument.builder(metadata)
                .addElement(TextElement.builder("  ＡＢＣ  ").build())
                .build();

        // 先 Unicode 规范化（全角→半角），再空白规范化
        CleanerPipeline pipeline = CleanerPipeline.of(
                new UnicodeNormalizer(),
                new WhitespaceNormalizer()
        );
        ParsedDocument result = pipeline.clean(doc);

        assertEquals(1, result.elements().size());
        assertEquals("ABC", ((TextElement) result.elements().get(0)).content());
    }

    @Test
    void metadata_preserved() {
        ParsedDocument doc = ParsedDocument.builder(metadata)
                .addElement(TextElement.builder("hello").build())
                .build();

        CleanerPipeline pipeline = CleanerPipeline.of(new WhitespaceNormalizer());
        ParsedDocument result = pipeline.clean(doc);

        assertEquals("test.txt", result.metadata().fileName());
        assertEquals("txt", result.metadata().format());
    }

    @Test
    void nullDocument_throwsException() {
        assertThrows(NullPointerException.class, () -> {
            CleanerPipeline pipeline = CleanerPipeline.of(new WhitespaceNormalizer());
            pipeline.clean(null);
        });
    }

    @Test
    void cleaners_returnsCleanerList() {
        WhitespaceNormalizer wn = new WhitespaceNormalizer();
        UnicodeNormalizer un = new UnicodeNormalizer();
        CleanerPipeline pipeline = CleanerPipeline.of(wn, un);

        assertEquals(2, pipeline.cleaners().size());
        assertSame(wn, pipeline.cleaners().get(0));
        assertSame(un, pipeline.cleaners().get(1));
    }

    @Test
    void metadataPageBoundariesSupplementaryCharactersAndRealProseSurvive() {
        var doc = ParsedDocument.builder(metadata)
                .addElement(TextElement.builder("Page 12 contains the confidential disclosure policy.")
                        .position(new DocumentPosition(1, 1, 0)).build())
                .addElement(TextElement.builder("😀𠀀").position(new DocumentPosition(2, 1, 0)).build())
                .addElement(TextElement.builder("kept").position(new DocumentPosition(2, 2, 6))
                        .putMetadata("section", "details").build()).build();
        var result = CleanerPipeline.of(new ControlCharacterRemover(), new BoilerplateRemover(),
                new ShortFragmentMerger()).clean(doc);
        assertEquals(doc.elements(), result.elements());
        assertEquals(doc.metadata(), result.metadata());
    }

    @Test
    void pipelineAndCustomFiltersOwnTheirConfiguration() {
        var rules = new java.util.regex.Pattern[]{java.util.regex.Pattern.compile("^drop")};
        DocumentCleaner[] sequence = {new BoilerplateRemover(rules)};
        var pipeline = CleanerPipeline.of(sequence);
        sequence[0] = new WhitespaceNormalizer();
        rules[0] = java.util.regex.Pattern.compile("keep");
        assertTrue(pipeline.clean(ParsedDocument.fromText("drop this")).elements().isEmpty());
        assertThrows(UnsupportedOperationException.class, pipeline.cleaners()::clear);
        assertThrows(NullPointerException.class, () -> CleanerPipeline.of((DocumentCleaner) null));
    }
}
