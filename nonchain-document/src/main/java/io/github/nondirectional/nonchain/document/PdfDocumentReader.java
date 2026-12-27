package io.github.nondirectional.nonchain.document;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.contentstream.PDFStreamEngine;
import org.apache.pdfbox.contentstream.operator.DrawObject;
import org.apache.pdfbox.contentstream.operator.Operator;
import org.apache.pdfbox.contentstream.operator.OperatorName;
import org.apache.pdfbox.contentstream.operator.state.Concatenate;
import org.apache.pdfbox.contentstream.operator.state.Restore;
import org.apache.pdfbox.contentstream.operator.state.Save;
import org.apache.pdfbox.cos.COSBase;
import org.apache.pdfbox.cos.COSName;
import org.apache.pdfbox.pdmodel.PDDocument;
import org.apache.pdfbox.pdmodel.PDPage;
import org.apache.pdfbox.pdmodel.graphics.image.PDImageXObject;
import org.apache.pdfbox.rendering.PDFRenderer;
import org.apache.pdfbox.text.PDFTextStripper;

import java.io.IOException;
import java.io.StringWriter;
import java.util.ArrayList;
import java.util.List;

/** Reads text and images in page order. OCR, when configured, replaces the contents of scanned documents. */
public final class PdfDocumentReader implements DocumentReader {
    private final OcrEngine engine;
    private final int scanThreshold;
    private final int renderDpi;
    private final double largeImageRatio;
    private final double imagePageRatio;

    public PdfDocumentReader() {
        this(null);
    }

    public PdfDocumentReader(OcrEngine engine) {
        this(engine, 50);
    }

    public PdfDocumentReader(OcrEngine engine, int scanThreshold) {
        this(engine, scanThreshold, 300);
    }

    public PdfDocumentReader(OcrEngine engine, int scanThreshold, int renderDpi) {
        this(engine, scanThreshold, renderDpi, 0.3, 0.5);
    }

    public PdfDocumentReader(OcrEngine engine, int scanThreshold, double largeImageRatio, double imagePageRatio) {
        this(engine, scanThreshold, 300, largeImageRatio, imagePageRatio);
    }

    public PdfDocumentReader(OcrEngine engine, int scanThreshold, int renderDpi,
                             double largeImageRatio, double imagePageRatio) {
        if (scanThreshold < 0 || renderDpi < 1 || !(largeImageRatio >= 0 && largeImageRatio <= 1)
                || !(imagePageRatio >= 0 && imagePageRatio <= 1)) {
            throw new IllegalArgumentException("Invalid PDF scan settings");
        }
        this.engine = engine;
        this.scanThreshold = scanThreshold;
        this.renderDpi = renderDpi;
        this.largeImageRatio = largeImageRatio;
        this.imagePageRatio = imagePageRatio;
    }

    @Override
    public boolean supports(String extension) {
        return "pdf".equalsIgnoreCase(extension);
    }

    @Override
    public ParsedDocument read(DocumentSource source) throws IOException {
        try (var pdf = Loader.loadPDF(source.bytes())) {
            var pages = new ArrayList<Page>();
            int heavy = 0;
            for (PDPage page : pdf.getPages()) {
                var entry = new Page(pages.size() + 1);
                var images = new ImageCollector(page, entry.images);
                images.processPage(page);
                if (images.maxRatio >= largeImageRatio) {
                    heavy++;
                }
                pages.add(entry);
            }
            // Read the page tree once. PDFTextStripper skips content-free pages.
            var buffer = new StringWriter();
            new PDFTextStripper() {
                @Override
                protected void endPage(PDPage page) throws IOException {
                    super.endPage(page);
                    int number = getCurrentPageNo();
                    pages.get(number - 1).text = Paragraphs.read(buffer.toString(), number);
                    buffer.getBuffer().setLength(0);
                }
            }.writeText(pdf, buffer);

            long chars = pages.stream().flatMap(p -> p.text.stream()).mapToLong(t -> t.content().length()).sum();
            boolean scanned = !pages.isEmpty() && (chars / pages.size() < scanThreshold
                    || (double) heavy / pages.size() >= imagePageRatio);
            var result = ParsedDocument.builder(source.describe("pdf").pageCount(pages.size())
                    .putAttribute("scanned", scanned).build());
            if (scanned && engine != null) {
                recognize(pdf, result);
            } else {
                for (var page : pages) {
                    page.appendTo(result);
                }
            }
            return result.build();
        }
    }

    private void recognize(PDDocument pdf, ParsedDocument.Builder result) throws IOException {
        var renderer = new PDFRenderer(pdf);
        int index = 0;
        for (var page : pdf.getPages()) {
            var bounds = page.getCropBox();
            Images.checkSize(bounds.getWidth() * (renderDpi / 72.0), bounds.getHeight() * (renderDpi / 72.0));
            var image = renderer.renderImageWithDPI(index, renderDpi);
            Images.recognize(engine, image, ++index).forEach(result::addElement);
        }
    }

    private static final class Page {
        final int number;
        final List<PDImageXObject> images = new ArrayList<>();
        List<TextElement> text = List.of();

        Page(int number) {
            this.number = number;
        }

        void appendTo(ParsedDocument.Builder output) throws IOException {
            text.forEach(output::addElement);
            int index = 0;
            for (var image : images) {
                byte[] png = Images.png(image.getImage());
                output.addElement(ImageElement.builder(png, "image/png")
                        .fileName("page" + number + "_image" + ++index + ".png")
                        .position(new DocumentPosition(number, null, null))
                        .width(image.getWidth()).height(image.getHeight()).build());
            }
        }
    }

    private static final class ImageCollector extends PDFStreamEngine {
        private final List<PDImageXObject> images;
        private final double area;
        private double maxRatio = -1;

        ImageCollector(PDPage page, List<PDImageXObject> images) {
            this.images = images;
            var bounds = page.getCropBox();
            area = (double) bounds.getWidth() * bounds.getHeight();
            addOperator(new DrawObject(this));
            addOperator(new Save(this));
            addOperator(new Restore(this));
            addOperator(new Concatenate(this));
        }

        @Override
        protected void processOperator(Operator operator, List<COSBase> operands) throws IOException {
            if (OperatorName.DRAW_OBJECT.equals(operator.getName()) && !operands.isEmpty()
                    && operands.getFirst() instanceof COSName name
                    && getResources().getXObject(name) instanceof PDImageXObject image) {
                Images.checkSize(image.getWidth(), image.getHeight());
                images.add(image);
                // The determinant measures painted area even for a rotated or skewed image.
                var m = getGraphicsState().getCurrentTransformationMatrix();
                if (area > 0) {
                    double painted = Math.abs((double) m.getScaleX() * m.getScaleY() - (double) m.getShearX() * m.getShearY());
                    maxRatio = Math.max(maxRatio, painted / area);
                }
            } else {
                super.processOperator(operator, operands);
            }
        }
    }
}
