package io.github.nondirectional.nonchain.document;

import org.junit.jupiter.api.Test;

import java.util.List;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

class DocumentSamplesTest {
    @Test
    void allOriginalSourcesKeepTheirIdentityAndOrder() throws Exception {
        var files = List.of("sample.txt", "sample.html", "sample.md", "sample.docx",
                "sample.pdf", "sample.png", "scanned.pdf");
        var readers = List.of(TextParser.utf8(), new HtmlDocumentReader(), new MarkdownDocumentReader(),
                new DocxDocumentReader(), new PdfDocumentReader(), new ImageDocumentReader());
        for (String name : files) {
            var source = Samples.source(name);
            var matches = readers.stream().filter(r -> r.supports(source.extension())).toList();
            assertEquals(1, matches.size(), name);
            var reader = matches.getFirst();
            assertTrue(reader.supports(source.extension().toUpperCase(java.util.Locale.ROOT)));
            assertFalse(reader.supports(null));
            var doc = reader.read(source);
            assertEquals(name, doc.metadata().fileName());
            assertEquals("v1", doc.metadata().attributes().get("version"));
            assertFalse(doc.elements().isEmpty(), name);
            if (!name.equals("sample.png") && !name.equals("scanned.pdf")) {
                assertFalse(doc.cleanText().isBlank(), name);
            }
            int page = 0;
            int line = 0;
            for (var element : doc.elements()) {
                var location = element.position();
                assertNotNull(location, name);
                if (location.pageNumber() != null) {
                    assertTrue(location.pageNumber() >= page, name);
                    if (page != location.pageNumber()) {
                        line = 0;
                    }
                    page = location.pageNumber();
                }
                if (location.lineNumber() != null) {
                    assertTrue(location.lineNumber() >= line, name);
                    line = location.lineNumber();
                }
            }
        }
    }

    @Test
    void ordinaryPdfSkipsRecognitionAndScannedPdfUsesEveryPage() throws Exception {
        var calls = new AtomicInteger();
        var reader = new PdfDocumentReader(image -> "text " + calls.incrementAndGet(), 50, 45);
        var plain = reader.read(Samples.source("sample.pdf"));
        assertEquals(11, plain.metadata().pageCount());
        assertEquals(false, plain.metadata().attributes().get("scanned"));
        assertEquals(0, calls.get());
        var scanned = reader.read(Samples.source("scanned.pdf"));
        assertEquals(16, scanned.metadata().pageCount());
        assertEquals(true, scanned.metadata().attributes().get("scanned"));
        assertEquals(16, calls.get());
        assertEquals(IntStream.rangeClosed(1, 16).boxed().toList(),
                scanned.elements().stream().map(element -> element.position().pageNumber()).toList());
        assertEquals("text 16", ((TextElement) scanned.elements().getLast()).content());
    }

    @Test
    void allOriginalSamplesYieldLocatedChunks() throws Exception {
        var readers = DocumentReaders.of(TextParser.utf8(), new HtmlDocumentReader(), new MarkdownDocumentReader(),
                new DocxDocumentReader(), new PdfDocumentReader(), new ImageDocumentReader());
        var splitter = new CompositeDocumentSplitter(new HeaderDocumentSplitter(List.of(1, 2, 3)),
                RecursiveCharacterSplitter.builder().chunkSize(80).chunkOverlap(10).build());
        for (String name : List.of("sample.txt", "sample.html", "sample.md", "sample.docx",
                "sample.pdf", "sample.png", "scanned.pdf")) {
            var chunks = splitter.split(readers.read(Samples.source(name)));
            assertFalse(chunks.isEmpty(), name);
            for (int i = 0; i < chunks.size(); i++) {
                var chunk = chunks.get(i);
                var metadata = chunk.metadata();
                assertEquals(name, metadata.get("fileName"));
                assertEquals(i, metadata.get("chunkIndex"));
                assertEquals("v1", metadata.get("version"));
                assertTrue(metadata.containsKey("page") || metadata.containsKey("line"));
                if (chunk.elementType() == ElementType.TEXT) {
                    assertTrue(chunk.content().codePointCount(0, chunk.content().length()) <= 80);
                }
            }
        }
    }
}
