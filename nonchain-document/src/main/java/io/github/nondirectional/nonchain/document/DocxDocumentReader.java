package io.github.nondirectional.nonchain.document;

import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFPictureData;
import org.w3c.dom.Node;

import java.io.IOException;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.function.Consumer;
import java.util.function.Predicate;
import java.util.regex.Pattern;

/** Reads the DOCX main body. A line identifies a one-based top-level paragraph, table or content control. */
public final class DocxDocumentReader implements DocumentReader {
    private static final Pattern HEADING = Pattern.compile("(?i)(?:heading\\s*)?([1-6])");
    private static final Set<String> BLOCKS = Set.of("p", "tbl", "sdt", "customXml", "ins", "moveTo");
    private static final Set<String> OMIT = Set.of("sdtPr", "sdtEndPr", "pPr", "rPr", "tblPr", "trPr",
            "tcPr", "del", "moveFrom", "instrText", "delText");

    @Override
    public boolean supports(String extension) {
        return "docx".equalsIgnoreCase(extension);
    }

    @Override
    public ParsedDocument read(DocumentSource source) throws IOException {
        var output = ParsedDocument.builder(source.describe("docx").build());
        try (var document = new XWPFDocument(source.inputStream())) {
            Node body = document.getDocument().getBody().getDomNode();
            var reader = new Body(document, body.getNamespaceURI(), output);
            int line = 0;
            for (Node node = body.getFirstChild(); node != null; node = node.getNextSibling()) {
                if ((reader.word(node) && BLOCKS.contains(node.getLocalName())) || alternate(node)) {
                    reader.block(node, new DocumentPosition(null, ++line, null));
                }
            }
        }
        return output.build();
    }

    private static boolean alternate(Node node) {
        return "AlternateContent".equals(node.getLocalName())
                && "http://schemas.openxmlformats.org/markup-compatibility/2006".equals(node.getNamespaceURI());
    }

    private record Body(XWPFDocument document, String namespace, ParsedDocument.Builder output) {
        private boolean word(Node node) {
            return node.getNodeType() == Node.ELEMENT_NODE && namespace.equals(node.getNamespaceURI());
        }

        private void block(Node root, DocumentPosition position) {
            walk(root, node -> {
                if (word(node) && node.getLocalName().equals("p")) {
                    var text = new StringBuilder();
                    int level = level(node);
                    content(node, text, image -> {
                        flush(text, level, position);
                        addPicture(image, position);
                    });
                    flush(text, level, position);
                    return false;
                }
                if (word(node) && node.getLocalName().equals("tbl")) {
                    table(node, position);
                    return false;
                }
                return true;
            });
        }

        private int level(Node paragraph) {
            var style = child(child(paragraph, "pPr"), "pStyle");
            if (style == null) {
                return 0;
            }
            var attribute = style.getAttributes().getNamedItemNS(namespace, "val");
            var match = HEADING.matcher(attribute == null ? "" : attribute.getNodeValue().strip());
            return match.matches() ? Integer.parseInt(match.group(1)) : 0;
        }

        private void flush(StringBuilder text, int level, DocumentPosition position) {
            String value = text.toString().strip();
            text.setLength(0);
            if (!value.isBlank()) {
                output.addElement(level == 0 ? TextElement.builder(value).position(position).build()
                        : HeadingElement.builder(level, value).position(position).build());
            }
        }

        private void table(Node table, DocumentPosition position) {
            var rows = new ArrayList<List<String>>();
            var pictures = new ArrayList<XWPFPictureData>();
            for (Node row : parts(table, "tr")) {
                var cells = new ArrayList<String>();
                for (Node cell : parts(row, "tc")) {
                    var text = new StringBuilder();
                    content(cell, text, pictures::add);
                    cells.add(text.toString().strip());
                }
                rows.add(cells);
            }
            if (!rows.isEmpty()) {
                output.addElement(TableElement.builder().position(position)
                        .headers(rows.getFirst()).rows(rows.subList(1, rows.size())).build());
            }
            // A table is atomic. Its pictures belong to this block, before the next paragraph.
            pictures.forEach(image -> addPicture(image, position));
        }

        private List<Node> parts(Node root, String name) {
            var matches = new ArrayList<Node>();
            walk(root, node -> {
                if (word(node) && node.getLocalName().equals(name)) {
                    matches.add(node);
                    return false;
                }
                return true;
            });
            return matches;
        }

        private void addPicture(XWPFPictureData image, DocumentPosition position) {
            output.addElement(ImageElement.builder(image.getData(), image.getPackagePart().getContentType())
                    .fileName(image.getFileName()).position(position).build());
        }

        private void content(Node root, StringBuilder text, Consumer<XWPFPictureData> images) {
            walk(root, node -> {
                if (word(node)) {
                    switch (node.getLocalName()) {
                        case "p" -> {
                            if (!text.isEmpty()) {
                                text.append('\n');
                            }
                        }
                        case "t" -> {
                            for (Node part = node.getFirstChild(); part != null; part = part.getNextSibling()) {
                                if (part.getNodeType() == Node.TEXT_NODE || part.getNodeType() == Node.CDATA_SECTION_NODE) {
                                    text.append(part.getNodeValue());
                                }
                            }
                        }
                        case "tab" -> text.append('\t');
                        case "br", "cr" -> text.append('\n');
                        case "noBreakHyphen" -> text.append('\u2011');
                        case "softHyphen" -> text.append('\u00ad');
                        default -> { }
                    }
                } else if ("blip".equals(node.getLocalName()) || "imagedata".equals(node.getLocalName())) {
                    var attrs = node.getAttributes();
                    for (int i = 0; i < attrs.getLength(); i++) {
                        var attr = attrs.item(i);
                        if ("embed".equals(attr.getLocalName()) || "id".equals(attr.getLocalName())) {
                            var image = document.getPictureDataByID(attr.getNodeValue());
                            if (image != null) {
                                images.accept(image);
                                break;
                            }
                        }
                    }
                }
                return true;
            });
        }

        // POI's text projections flatten controls and lose pictures. Walk the body XML in order
        // and stop descent when a complete block has already been consumed.
        private void walk(Node root, Predicate<Node> descend) {
            var pending = new ArrayDeque<Node>();
            pending.push(root);
            while (!pending.isEmpty()) {
                var node = pending.pop();
                if ((word(node) && OMIT.contains(node.getLocalName())) || !descend.test(node)) {
                    continue;
                }
                if (alternate(node)) {
                    var selected = selectBranch(node);
                    if (selected != null) {
                        pending.push(selected);
                    }
                    continue;
                }
                for (Node next = node.getLastChild(); next != null; next = next.getPreviousSibling()) {
                    if (next.getNodeType() == Node.ELEMENT_NODE) {
                        pending.push(next);
                    }
                }
            }
        }

        private Node selectBranch(Node alternate) {
            Node fallback = null;
            for (Node node = alternate.getFirstChild(); node != null; node = node.getNextSibling()) {
                if (!alternate.getNamespaceURI().equals(node.getNamespaceURI())) {
                    continue;
                }
                if ("Choice".equals(node.getLocalName()) && supported(node)) {
                    return node;
                }
                if ("Fallback".equals(node.getLocalName())) {
                    fallback = node;
                }
            }
            return fallback;
        }

        private boolean supported(Node choice) {
            var requires = choice.getAttributes().getNamedItem("Requires");
            if (requires == null || requires.getNodeValue().isBlank()) {
                return false;
            }
            for (String prefix : requires.getNodeValue().strip().split("\\s+")) {
                String uri = resolve(choice, prefix);
                if (!namespace.equals(uri) && !"http://schemas.openxmlformats.org/drawingml/2006/main".equals(uri)
                        && !"http://schemas.openxmlformats.org/drawingml/2006/picture".equals(uri)
                        && !"urn:schemas-microsoft-com:vml".equals(uri)) {
                    return false;
                }
            }
            return true;
        }

        // XMLBeans DOM only implements the Level 2 namespace APIs.
        private static String resolve(Node node, String prefix) {
            for (Node parent = node; parent != null && parent.getNodeType() == Node.ELEMENT_NODE;
                    parent = parent.getParentNode()) {
                var declaration = parent.getAttributes().getNamedItem("xmlns:" + prefix);
                if (declaration != null) {
                    return declaration.getNodeValue();
                }
            }
            return null;
        }

        private static Node child(Node parent, String name) {
            if (parent != null) {
                for (Node node = parent.getFirstChild(); node != null; node = node.getNextSibling()) {
                    if (name.equals(node.getLocalName())) {
                        return node;
                    }
                }
            }
            return null;
        }
    }
}
