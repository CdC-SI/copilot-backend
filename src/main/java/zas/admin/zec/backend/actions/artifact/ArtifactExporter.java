package zas.admin.zec.backend.actions.artifact;

import com.openhtmltopdf.outputdevice.helper.ExternalResourceControlPriority;
import com.openhtmltopdf.pdfboxout.PdfRendererBuilder;
import org.apache.poi.xwpf.usermodel.Borders;
import org.apache.poi.xwpf.usermodel.UnderlinePatterns;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.apache.poi.xwpf.usermodel.XWPFRun;
import org.apache.poi.xwpf.usermodel.XWPFTable;
import org.commonmark.Extension;
import org.commonmark.ext.gfm.tables.TableBlock;
import org.commonmark.ext.gfm.tables.TableCell;
import org.commonmark.ext.gfm.tables.TablesExtension;
import org.commonmark.node.AbstractVisitor;
import org.commonmark.node.BlockQuote;
import org.commonmark.node.BulletList;
import org.commonmark.node.Code;
import org.commonmark.node.Emphasis;
import org.commonmark.node.FencedCodeBlock;
import org.commonmark.node.HardLineBreak;
import org.commonmark.node.Heading;
import org.commonmark.node.HtmlBlock;
import org.commonmark.node.HtmlInline;
import org.commonmark.node.Image;
import org.commonmark.node.IndentedCodeBlock;
import org.commonmark.node.Link;
import org.commonmark.node.ListItem;
import org.commonmark.node.Node;
import org.commonmark.node.OrderedList;
import org.commonmark.node.Paragraph;
import org.commonmark.node.SoftLineBreak;
import org.commonmark.node.StrongEmphasis;
import org.commonmark.node.Text;
import org.commonmark.node.ThematicBreak;
import org.commonmark.parser.Parser;
import org.commonmark.renderer.html.HtmlRenderer;
import org.springframework.stereotype.Component;
import org.springframework.web.util.HtmlUtils;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.UncheckedIOException;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Export d'un document (F4a2) : Markdown (CommonMark et tableaux GFM) vers DOCX (POI) ou PDF (openhtmltopdf). Le HTML
 * brut du Markdown est échappé et aucune ressource externe n'est chargée (images, feuilles de style) : l'export ne fait
 * aucune requête réseau.
 */
@Component
public class ArtifactExporter {

    /** Formats d'export, avec leur type MIME et leur extension. */
    public enum Format {
        DOCX("application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
        PDF("application/pdf");

        private final String mediaType;

        Format(String mediaType) {
            this.mediaType = mediaType;
        }

        public String mediaType() {
            return mediaType;
        }

        public String extension() {
            return name().toLowerCase(Locale.ROOT);
        }

        /** @throws ArtifactException format inconnu */
        public static Format of(String format) {
            for (var value : values()) {
                if (value.extension().equalsIgnoreCase(format == null ? "" : format.strip())) {
                    return value;
                }
            }
            throw ArtifactException.invalid("Format d'export inconnu : docx ou pdf.");
        }
    }

    private static final List<Extension> EXTENSIONS = List.of(TablesExtension.create());
    private static final Parser PARSER = Parser.builder().extensions(EXTENSIONS).build();
    private static final HtmlRenderer HTML = HtmlRenderer.builder().extensions(EXTENSIONS)
            .escapeHtml(true).sanitizeUrls(true).build();
    private static final String PDF_STYLE = """
            @page { size: A4; margin: 2cm; }
            body { font-family: sans-serif; font-size: 11pt; line-height: 1.4; }
            h1 { font-size: 18pt; } h2 { font-size: 15pt; } h3 { font-size: 13pt; }
            table { border-collapse: collapse; width: 100%; }
            th, td { border: 1px solid #999; padding: 4px 6px; text-align: left; vertical-align: top; }
            th { background: #eee; }
            pre, code { font-family: monospace; font-size: 10pt; }
            pre { background: #f4f4f4; padding: 6px; white-space: pre-wrap; }
            blockquote { margin-left: 0; padding-left: 10px; border-left: 3px solid #ccc; color: #444; }
            """;
    private static final String MONOSPACE = "Courier New";
    private static final int[] HEADING_SIZES = {18, 15, 13, 12, 11, 11};
    private static final int INDENT_TWIPS = 360;
    /** Caractères interdits en XML 1.0 (DOCX et XHTML du PDF), un saut de page copié-collé par exemple. */
    private static final Pattern XML_INVALID =
            Pattern.compile("[^\\t\\n\\r\\x{20}-\\x{D7FF}\\x{E000}-\\x{FFFD}\\x{10000}-\\x{10FFFF}]");

    public byte[] export(Artifact artifact, Format format) {
        var document = PARSER.parse(xmlSafe(artifact.content()));
        return switch (format) {
            case DOCX -> docx(document);
            case PDF -> pdf(xmlSafe(artifact.title()), document);
        };
    }

    /**
     * Fragment HTML du Markdown (HTML brut échappé, URL dangereuses neutralisées), corps des mails (F25b). Les images
     * sont remplacées par leur texte alternatif : une image distante chargée par le client mail divulguerait l'ouverture
     * du message (et toute donnée placée dans son URL) à un serveur tiers.
     */
    public static String toHtml(String markdown) {
        var document = PARSER.parse(markdown);
        document.accept(new AbstractVisitor() {
            @Override
            public void visit(Image image) {
                var alt = new StringBuilder();
                image.accept(new AbstractVisitor() {
                    @Override
                    public void visit(Text text) {
                        alt.append(text.getLiteral());
                    }

                    @Override
                    public void visit(Code code) {
                        alt.append(code.getLiteral());
                    }
                });
                image.insertBefore(new Text(alt.toString()));
                image.unlink();
            }
        });
        return HTML.render(document);
    }

    private static String xmlSafe(String text) {
        return XML_INVALID.matcher(text).replaceAll(" ");
    }

    private static byte[] pdf(String title, Node document) {
        var html = """
                <html><head><meta charset="UTF-8"/><title>%s</title><style>%s</style></head><body>%s</body></html>"""
                .formatted(HtmlUtils.htmlEscape(title, "UTF-8"), PDF_STYLE, HTML.render(document));
        try (var out = new ByteArrayOutputStream()) {
            new PdfRendererBuilder()
                    .useFastMode()
                    .useExternalResourceAccessControl((uri, type) -> false,
                            ExternalResourceControlPriority.RUN_BEFORE_RESOLVING_URI)
                    .useExternalResourceAccessControl((uri, type) -> false,
                            ExternalResourceControlPriority.RUN_AFTER_RESOLVING_URI)
                    .withHtmlContent(html, null)
                    .toStream(out)
                    .run();
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static byte[] docx(Node document) {
        try (var docx = new XWPFDocument(); var out = new ByteArrayOutputStream()) {
            new DocxWriter(docx).blocks(document, 0);
            docx.write(out);
            return out.toByteArray();
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    /** Écrit les blocs Markdown dans le document Word ; les listes et citations sont rendues par retrait. */
    private record DocxWriter(XWPFDocument docx) {

        void blocks(Node parent, int indent) {
            for (var node = parent.getFirstChild(); node != null; node = node.getNext()) {
                block(node, indent);
            }
        }

        private void block(Node node, int indent) {
            switch (node) {
                case Heading heading -> inlines(paragraph(indent), heading, headingStyle(heading));
                case Paragraph p -> inlines(paragraph(indent), p, Style.PLAIN);
                case BulletList list -> items(list, indent, null);
                case OrderedList list -> items(list, indent, list.getMarkerStartNumber());
                case BlockQuote quote -> blocks(quote, indent + 1);
                case FencedCodeBlock code -> code(code.getLiteral(), indent);
                case IndentedCodeBlock code -> code(code.getLiteral(), indent);
                case HtmlBlock html -> code(html.getLiteral(), indent);
                case ThematicBreak ignored -> paragraph(indent).setBorderBottom(Borders.SINGLE);
                case TableBlock table -> table(table);
                default -> blocks(node, indent);
            }
        }

        private void items(Node list, int indent, Integer start) {
            int number = start == null ? 0 : start;
            for (var item = list.getFirstChild(); item != null; item = item.getNext()) {
                var marker = start == null ? "• " : (number++) + ". ";
                var first = item.getFirstChild();
                var paragraph = paragraph(indent + 1);
                paragraph.setIndentationHanging(INDENT_TWIPS);
                paragraph.createRun().setText(marker);
                // Le marqueur ouvre le premier paragraphe ou titre ; avant tout autre bloc, il occupe sa propre ligne.
                switch (first) {
                    case Paragraph p -> inlines(paragraph, p, Style.PLAIN);
                    case Heading h -> inlines(paragraph, h, headingStyle(h));
                    case null, default -> {
                        if (first != null) {
                            block(first, indent + 1);
                        }
                    }
                }
                for (var child = first == null ? null : first.getNext(); child != null; child = child.getNext()) {
                    block(child, indent + 1);
                }
            }
        }

        private static Style headingStyle(Heading heading) {
            return new Style(true, false, HEADING_SIZES[Math.min(heading.getLevel(), HEADING_SIZES.length) - 1]);
        }

        private void code(String literal, int indent) {
            var run = paragraph(indent).createRun();
            run.setFontFamily(MONOSPACE);
            var lines = literal.stripTrailing().split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) {
                    run.addBreak();
                }
                run.setText(lines[i]);
            }
        }

        private void table(TableBlock block) {
            int columns = 0;
            for (var row = firstRow(block); row != null; row = nextRow(row)) {
                columns = Math.max(columns, count(row));
            }
            XWPFTable table = null;
            for (var row = firstRow(block); row != null; row = nextRow(row)) {
                var tableRow = table == null ? (table = docx.createTable(1, columns)).getRow(0) : table.createRow();
                int i = 0;
                for (var cell = row.getFirstChild(); cell != null; cell = cell.getNext(), i++) {
                    var paragraph = tableRow.getCell(i).getParagraphs().getFirst();
                    inlines(paragraph, cell, ((TableCell) cell).isHeader() ? Style.BOLD : Style.PLAIN);
                }
            }
        }

        /** Lignes du tableau, en-tête compris, dans l'ordre. */
        private static Node firstRow(TableBlock block) {
            var section = block.getFirstChild();
            return section == null ? null : section.getFirstChild();
        }

        private static Node nextRow(Node row) {
            if (row.getNext() != null) {
                return row.getNext();
            }
            var section = row.getParent().getNext();
            return section == null ? null : section.getFirstChild();
        }

        private static int count(Node row) {
            int count = 0;
            for (var cell = row.getFirstChild(); cell != null; cell = cell.getNext()) {
                count++;
            }
            return count;
        }

        private XWPFParagraph paragraph(int indent) {
            var paragraph = docx.createParagraph();
            if (indent > 0) {
                paragraph.setIndentationLeft(indent * INDENT_TWIPS);
            }
            return paragraph;
        }

        private void inlines(XWPFParagraph paragraph, Node parent, Style style) {
            for (var node = parent.getFirstChild(); node != null; node = node.getNext()) {
                switch (node) {
                    case Text text -> run(paragraph, style).setText(text.getLiteral());
                    case Code code -> {
                        var run = run(paragraph, style);
                        run.setFontFamily(MONOSPACE);
                        run.setText(code.getLiteral());
                    }
                    case HtmlInline html -> run(paragraph, style).setText(html.getLiteral());
                    case SoftLineBreak ignored -> run(paragraph, style).setText(" ");
                    case HardLineBreak ignored -> run(paragraph, style).addBreak();
                    case Emphasis emphasis -> inlines(paragraph, emphasis, style.withItalic());
                    case StrongEmphasis strong -> inlines(paragraph, strong, style.withBold());
                    case Link link -> link(paragraph, link, style);
                    case Image image -> inlines(paragraph, image, style);
                    default -> inlines(paragraph, node, style);
                }
            }
        }

        private void link(XWPFParagraph paragraph, Link link, Style style) {
            var url = link.getDestination();
            if (url == null || !(url.startsWith("http://") || url.startsWith("https://") || url.startsWith("mailto:"))) {
                inlines(paragraph, link, style);
                return;
            }
            var hyperlink = paragraph.createHyperlinkRun(url);
            hyperlink.setColor("0563C1");
            hyperlink.setUnderline(UnderlinePatterns.SINGLE);
            style.apply(hyperlink);
            var lines = text(link).split("\n", -1);
            for (int i = 0; i < lines.length; i++) {
                if (i > 0) {
                    hyperlink.addBreak();
                }
                hyperlink.setText(lines[i]);
            }
        }

        private static String text(Node parent) {
            var text = new StringBuilder();
            for (var node = parent.getFirstChild(); node != null; node = node.getNext()) {
                switch (node) {
                    case Text t -> text.append(t.getLiteral());
                    case Code c -> text.append(c.getLiteral());
                    case HtmlInline h -> text.append(h.getLiteral());
                    case HardLineBreak ignored -> text.append('\n');
                    case SoftLineBreak ignored -> text.append(' ');
                    default -> text.append(text(node));
                }
            }
            return text.toString();
        }

        private static XWPFRun run(XWPFParagraph paragraph, Style style) {
            var run = paragraph.createRun();
            style.apply(run);
            return run;
        }
    }

    /** Mise en forme courante des runs (gras, italique, taille de titre). */
    private record Style(boolean bold, boolean italic, int size) {

        static final Style PLAIN = new Style(false, false, 0);
        static final Style BOLD = new Style(true, false, 0);

        Style withBold() {
            return new Style(true, italic, size);
        }

        Style withItalic() {
            return new Style(bold, true, size);
        }

        void apply(XWPFRun run) {
            run.setBold(bold);
            run.setItalic(italic);
            if (size > 0) {
                run.setFontSize(size);
            }
        }
    }
}
