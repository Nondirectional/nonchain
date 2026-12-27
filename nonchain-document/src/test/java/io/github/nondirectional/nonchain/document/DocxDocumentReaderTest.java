package io.github.nondirectional.nonchain.document;

import org.apache.poi.common.usermodel.PictureType;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayOutputStream;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

class DocxDocumentReaderTest {
    @Test
    void paragraphRunsImagesAndTablesStayInBodyOrder() throws Exception {
        var bytes = new ByteArrayOutputStream();
        var image = Samples.source("sample.png");
        try (var doc = new XWPFDocument()) {
            var heading = doc.createParagraph();
            heading.setStyle("Heading2");
            heading.createRun().setText("Overview");
            var paragraph = doc.createParagraph();
            paragraph.createRun().setText("be");
            var run = paragraph.createRun();
            run.setText("fore");
            run.addPicture(image.inputStream(), PictureType.PNG, "image.png", 10000, 10000);
            run.setText("after");
            var table = doc.createTable(2, 1);
            table.getRow(0).getCell(0).setText("key");
            table.getRow(1).getCell(0).setText("value");
            doc.createParagraph().createRun().setText("end");
            doc.write(bytes);
        }
        var result = new DocxDocumentReader().read(DocumentSource.of(bytes.toByteArray(), "mixed.docx"));
        assertEquals(List.of(ElementType.HEADING, ElementType.TEXT, ElementType.IMAGE, ElementType.TEXT,
                ElementType.TABLE, ElementType.TEXT), result.elements().stream().map(DocumentElement::elementType).toList());
        assertEquals(2, ((HeadingElement) result.elements().getFirst()).level());
        assertEquals("before", ((TextElement) result.elements().get(1)).content());
        var embedded = (ImageElement) result.elements().get(2);
        assertArrayEquals(image.bytes(), embedded.data());
        assertEquals("image/png", embedded.mimeType());
        assertEquals("after", ((TextElement) result.elements().get(3)).content());
        assertEquals(List.of("key"), ((TableElement) result.elements().get(4)).headers());
        assertEquals(List.of(List.of("value")), ((TableElement) result.elements().get(4)).rows());
        assertEquals(List.of(1, 2, 2, 2, 3, 4), result.elements().stream().map(e -> e.position().lineNumber()).toList());
        assertEquals("end", ((TextElement) result.elements().getLast()).content());
    }

    @Test
    void originalSamplePreservesSourceOrderAndTables() throws Exception {
        var source = Samples.source("sample.docx");
        var result = new DocxDocumentReader().read(source);
        assertEquals("sample.docx", result.metadata().fileName());
        assertEquals("v1", result.metadata().attributes().get("version"));
        assertFalse(result.cleanText().isBlank());
        int previous = 0;
        for (var item : result.elements()) {
            int coordinate = item.position().lineNumber();
            assertTrue(coordinate >= previous);
            previous = coordinate;
        }
        try (var original = new XWPFDocument(source.inputStream())) {
            assertFalse(original.getTables().isEmpty());
            assertEquals(original.getTables().size(), result.elements().stream().filter(TableElement.class::isInstance).count());
            assertEquals(original.getParagraphs().getFirst().getText().strip(),
                    result.cleanText().lines().findFirst().orElseThrow());
        }
    }

    @Test
    void embeddedPicturesFollowTheTableAtItsSourcePosition() throws Exception {
        var bytes = new ByteArrayOutputStream();
        var image = Samples.source("sample.png");
        try (var doc = new XWPFDocument()) {
            var table = doc.createTable(2, 1);
            table.getRow(0).getCell(0).setText("Figure");
            var cell = table.getRow(1).getCell(0);
            var run = cell.getParagraphs().getFirst().createRun();
            run.setText("diagram");
            run.addPicture(image.inputStream(), PictureType.PNG, "image.png", 8000, 8000);
            doc.createParagraph().createRun().setText("end");
            doc.write(bytes);
        }
        var result = new DocxDocumentReader().read(DocumentSource.of(bytes.toByteArray(), "table.docx"));
        assertEquals(List.of(ElementType.TABLE, ElementType.IMAGE, ElementType.TEXT),
                result.elements().stream().map(DocumentElement::elementType).toList());
        var table = assertInstanceOf(TableElement.class, result.elements().getFirst());
        assertEquals(List.of(List.of("diagram")), table.rows());
        var picture = assertInstanceOf(ImageElement.class, result.elements().get(1));
        assertArrayEquals(image.bytes(), picture.data());
        assertEquals(table.position(), picture.position());
        assertEquals(1, picture.position().lineNumber());
        assertEquals("end", assertInstanceOf(TextElement.class, result.elements().getLast()).content());
    }

    @Test
    void inlineAndBlockContentControlsYieldTheirTextInBodyOrder() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var doc = new XWPFDocument()) {
            var paragraph = doc.createParagraph();
            paragraph.createRun().setText("before");
            var inline = paragraph.getCTP().addNewSdt();
            inline.addNewSdtPr();
            inline.addNewSdtContent().addNewR().addNewT().setStringValue("inside");
            paragraph.createRun().setText("after");
            var block = doc.getDocument().getBody().addNewSdt();
            block.addNewSdtPr();
            block.addNewSdtContent().addNewP().addNewR().addNewT().setStringValue("block");
            doc.createParagraph().createRun().setText("end");
            doc.write(bytes);
        }
        var source = DocumentSource.of(bytes.toByteArray(), "controls.docx");
        var reader = new DocxDocumentReader();
        var document = reader.read(source);
        assertEquals("beforeinsideafter\n\nblock\n\nend", document.cleanText());
        assertEquals(document.cleanText(), reader.read(source).cleanText());
        assertEquals(List.of(1, 2, 3), document.elements().stream().map(e -> e.position().lineNumber()).toList());
    }

    @Test
    void nestedControlsKeepImagesAndTextButNotProperties() throws Exception {
        var image = Samples.source("sample.png");
        var bytes = new ByteArrayOutputStream();
        try (var doc = new XWPFDocument()) {
            var first = doc.createParagraph();
            first.createRun().setText("before");
            var picture = first.createRun();
            picture.addPicture(image.inputStream(), PictureType.PNG, "fig.png", 10000, 10000);
            var inline = first.getCTP().addNewSdt();
            inline.addNewSdtPr().addNewAlias().setVal("non-body");
            inline.addNewSdtContent().addNewR().set(picture.getCTR());
            first.createRun().setText("after");
            var block = doc.getDocument().getBody().addNewSdt();
            block.addNewSdtPr();
            var paragraph = block.addNewSdtContent().addNewP();
            var nested = paragraph.addNewSdt();
            nested.addNewSdtPr();
            var content = nested.addNewSdtContent();
            content.addNewR().addNewT().setStringValue("inside");
            content.addNewR().set(picture.getCTR());
            content.addNewR().addNewT().setStringValue("tail");
            first.removeRun(1);
            doc.createParagraph().createRun().setText("end");
            doc.write(bytes);
        }
        var source = DocumentSource.of(bytes.toByteArray(), "nested.docx");
        var reader = new DocxDocumentReader();
        var document = reader.read(source);
        var repeated = reader.read(source);
        assertEquals(document.cleanText(), repeated.cleanText());
        assertEquals(List.of(ElementType.TEXT, ElementType.IMAGE, ElementType.TEXT, ElementType.TEXT,
                ElementType.IMAGE, ElementType.TEXT, ElementType.TEXT),
                document.elements().stream().map(DocumentElement::elementType).toList());
        assertEquals("before\n\nafter\n\ninside\n\ntail\n\nend", document.cleanText());
        assertEquals(List.of(1, 1, 1, 2, 2, 2, 3),
                document.elements().stream().map(e -> e.position().lineNumber()).toList());
        for (int i : List.of(1, 4)) {
            assertArrayEquals(image.bytes(), ((ImageElement) document.elements().get(i)).data());
            assertArrayEquals(image.bytes(), ((ImageElement) repeated.elements().get(i)).data());
        }
    }

    @Test
    void tableAndHeadingInsideBlockControlStayStructured() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var doc = new XWPFDocument()) {
            var block = doc.getDocument().getBody().addNewSdt();
            block.addNewSdtPr();
            var content = block.addNewSdtContent();
            var heading = content.addNewP();
            heading.addNewPPr().addNewPStyle().setVal("Heading 3");
            heading.addNewR().addNewT().setStringValue("title");
            var table = content.addNewTbl();
            table.addNewTr().addNewTc().addNewP().addNewR().addNewT().setStringValue("key");
            var cell = table.addNewTr().addNewTc().addNewP().addNewSdt();
            cell.addNewSdtPr();
            cell.addNewSdtContent().addNewR().addNewT().setStringValue("value");
            doc.createParagraph().createRun().setText("after");
            doc.write(bytes);
        }
        var doc = new DocxDocumentReader().read(DocumentSource.of(bytes.toByteArray(), "control-table.docx"));
        assertEquals(3, doc.elements().size());
        assertEquals(3, assertInstanceOf(HeadingElement.class, doc.elements().getFirst()).level());
        var table = assertInstanceOf(TableElement.class, doc.elements().get(1));
        assertEquals(List.of("key"), table.headers());
        assertEquals(List.of(List.of("value")), table.rows());
        assertEquals(new DocumentPosition(null, 1, null), table.position());
        assertEquals(2, doc.elements().getLast().position().lineNumber());
    }

    @Test
    void compatibilityAlternativesDoNotDuplicateTextOrReadDeletedRuns() throws Exception {
        var bytes = new ByteArrayOutputStream();
        try (var doc = new XWPFDocument()) {
            var body = org.openxmlformats.schemas.wordprocessingml.x2006.main.CTBody.Factory.parse("""
                    <xml-fragment xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main"
                            xmlns:x="urn:unsupported"
                            xmlns:mc="http://schemas.openxmlformats.org/markup-compatibility/2006">
                      <w:p>
                        <w:r><w:t>left</w:t></w:r>
                        <w:del><w:r><w:delText>deleted</w:delText></w:r></w:del>
                        <mc:AlternateContent>
                          <mc:Choice Requires="w"><w:r><w:t>visible</w:t></w:r></mc:Choice>
                          <mc:Fallback><w:r><w:t>duplicate</w:t></w:r></mc:Fallback>
                        </mc:AlternateContent>
                        <w:r><w:t>right</w:t></w:r>
                      </w:p>
                      <mc:AlternateContent>
                        <mc:Choice Requires="x"><x:item/></mc:Choice>
                        <mc:Choice Requires="w"><w:p><w:r><w:t>preferred</w:t></w:r></w:p></mc:Choice>
                        <mc:Fallback><w:p><w:r><w:t>alternative</w:t></w:r></w:p></mc:Fallback>
                      </mc:AlternateContent>
                      <mc:AlternateContent>
                        <mc:Choice Requires="w x"><x:item/></mc:Choice>
                        <mc:Fallback><w:p><w:r><w:t>fallback</w:t></w:r></w:p></mc:Fallback>
                      </mc:AlternateContent>
                    </xml-fragment>
                    """);
            doc.getDocument().setBody(body);
            doc.write(bytes);
        }
        var doc = new DocxDocumentReader().read(DocumentSource.of(bytes.toByteArray(), "alternatives.docx"));
        assertEquals("leftvisibleright\n\npreferred\n\nfallback", doc.cleanText());
        assertEquals(3, doc.elements().getLast().position().lineNumber());
    }
}
