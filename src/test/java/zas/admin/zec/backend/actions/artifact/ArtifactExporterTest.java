package zas.admin.zec.backend.actions.artifact;

import org.apache.pdfbox.Loader;
import org.apache.pdfbox.text.PDFTextStripper;
import org.apache.poi.xwpf.usermodel.Borders;
import org.apache.poi.xwpf.usermodel.XWPFDocument;
import org.apache.poi.xwpf.usermodel.XWPFHyperlinkRun;
import org.apache.poi.xwpf.usermodel.XWPFParagraph;
import org.junit.jupiter.api.Test;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** F4a2 : export Markdown vers DOCX et PDF, relus avec POI et PDFBox. */
class ArtifactExporterTest {

    private static final String MARKDOWN = """
            # Décision de rente

            Madame, votre demande du **3 mars** est *acceptée*, voir [le mémento](https://www.ahv-iv.ch/memento) \
            et [ceci](javascript:alert(1)).
            Ligne suivante avec `code`.\\
            Après saut.

            ## Détails

            - premier point
            - second point
              1. sous-point

            3. troisième
            4. quatrième

            > Citation importante

            ```
            ligne 1
            ligne 2
            ```

                indenté

            <div>html brut</div>

            ---

            | Prestation | Montant |
            |------------|---------|
            | Rente      | 1 200   |
            | Allocation | 300     |

            ![schéma](https://example.org/image.png) et <b>inline</b>
            """;

    private final ArtifactExporter exporter = new ArtifactExporter();
    private final Artifact artifact = new Artifact(UUID.randomUUID(), "user", "conv", Artifact.DOCUMENT,
            "Décision <rente>", MARKDOWN, Instant.EPOCH, Instant.EPOCH);

    @Test
    void docx_rendersTheMarkdownStructure() throws IOException {
        try (var docx = new XWPFDocument(new ByteArrayInputStream(
                exporter.export(artifact, ArtifactExporter.Format.DOCX)))) {
            var paragraphs = docx.getParagraphs();
            var texts = paragraphs.stream().map(XWPFParagraph::getText).toList();

            var title = paragraphs.getFirst();
            assertEquals("Décision de rente", title.getText());
            assertTrue(title.getRuns().getFirst().isBold());
            assertEquals(18, title.getRuns().getFirst().getFontSizeAsDouble());

            var body = paragraphs.get(1);
            assertTrue(body.getText().startsWith("Madame, votre demande du 3 mars est acceptée, voir le mémento"),
                    body.getText());
            assertTrue(body.getRuns().stream().anyMatch(r -> "3 mars".equals(r.text()) && r.isBold()));
            assertTrue(body.getRuns().stream().anyMatch(r -> "acceptée".equals(r.text()) && r.isItalic()));
            var link = body.getRuns().stream().filter(XWPFHyperlinkRun.class::isInstance)
                    .map(XWPFHyperlinkRun.class::cast).findFirst().orElseThrow();
            assertEquals("le mémento", link.text());
            assertEquals("https://www.ahv-iv.ch/memento", link.getHyperlink(docx).getURL());
            assertEquals(1, body.getRuns().stream().filter(XWPFHyperlinkRun.class::isInstance).count(),
                    "lien javascript: rendu en texte seul");
            assertTrue(body.getText().contains("ceci"));
            assertTrue(body.getRuns().stream().anyMatch(r -> "code".equals(r.text())
                    && "Courier New".equals(r.getFontFamily())));
            assertTrue(body.getText().contains("Après saut."));

            assertTrue(texts.contains("• premier point"), texts.toString());
            assertTrue(texts.contains("1. sous-point"), texts.toString());
            assertTrue(texts.contains("3. troisième") && texts.contains("4. quatrième"), texts.toString());
            var quote = paragraphs.stream().filter(p -> p.getText().equals("Citation importante")).findFirst()
                    .orElseThrow();
            assertTrue(quote.getIndentationLeft() > 0);
            assertTrue(texts.contains("ligne 1\nligne 2"), texts.toString());
            assertTrue(texts.contains("indenté"), texts.toString());
            assertTrue(texts.contains("<div>html brut</div>"), texts.toString());
            assertTrue(paragraphs.stream().anyMatch(p -> p.getBorderBottom() == Borders.SINGLE));
            assertTrue(texts.contains("schéma et <b>inline</b>"), texts.toString());

            var table = docx.getTables().getFirst();
            assertEquals(3, table.getNumberOfRows());
            assertEquals("Prestation", table.getRow(0).getCell(0).getText());
            assertTrue(table.getRow(0).getCell(0).getParagraphs().getFirst().getRuns().getFirst().isBold());
            assertEquals("300", table.getRow(2).getCell(1).getText());
        }
    }

    @Test
    void pdf_rendersTheTextWithoutLoadingExternalResources() throws IOException {
        var bytes = exporter.export(artifact, ArtifactExporter.Format.PDF);

        try (var pdf = Loader.loadPDF(bytes)) {
            assertEquals("Décision <rente>", pdf.getDocumentInformation().getTitle());
            var text = new PDFTextStripper().getText(pdf);
            assertTrue(text.contains("Décision de rente"), text);
            assertTrue(text.contains("Rente") && text.contains("1 200"), text);
            assertTrue(text.contains("<div>html brut</div>"), "HTML brut échappé : " + text);
        }
    }

    @Test
    void format_isParsedFromItsExtension() {
        assertEquals(ArtifactExporter.Format.DOCX, ArtifactExporter.Format.of(" DOCX "));
        assertEquals(ArtifactExporter.Format.PDF, ArtifactExporter.Format.of("pdf"));
        assertEquals("application/pdf", ArtifactExporter.Format.PDF.mediaType());
        assertEquals("ARTIFACT_INVALID", assertThrows(ArtifactException.class,
                () -> ArtifactExporter.Format.of("odt")).getMessage());
        assertThrows(ArtifactException.class, () -> ArtifactExporter.Format.of(null));
    }

    @Test
    void reviewEdgeCases_listMarkersLinkLabelsAndXmlInvalidCharacters() throws IOException {
        var markdown = new Artifact(UUID.randomUUID(), "user", "conv", Artifact.DOCUMENT, "Titre\fcollé", """
                1. # Conditions
                2. ```
                   code
                   ```
                3.

                [A\\
                B<br>C](https://example.org) saut\fde page
                """, Instant.EPOCH, Instant.EPOCH);
        try (var docx = new XWPFDocument(new ByteArrayInputStream(
                exporter.export(markdown, ArtifactExporter.Format.DOCX)))) {
            var texts = docx.getParagraphs().stream().map(XWPFParagraph::getText).toList();
            assertEquals("1. Conditions", texts.get(0));
            assertEquals("2. ", texts.get(1));
            assertEquals("code", texts.get(2));
            assertEquals("3. ", texts.get(3));
            assertEquals("A\nB<br>C saut de page", texts.get(4));
            assertTrue(docx.getParagraphs().getFirst().getRuns().get(1).isBold());
        }
        try (var pdf = Loader.loadPDF(exporter.export(markdown, ArtifactExporter.Format.PDF))) {
            assertEquals("Titre collé", pdf.getDocumentInformation().getTitle());
            assertTrue(new PDFTextStripper().getText(pdf).contains("saut de page"));
        }
    }

    @Test
    void emptyTable_andDeepHeading_areExported() throws IOException {
        var markdown = new Artifact(UUID.randomUUID(), "user", "conv", Artifact.DOCUMENT, "t",
                "###### Petit titre\n\n| A | B |\n|---|---|\n", Instant.EPOCH, Instant.EPOCH);
        try (var docx = new XWPFDocument(new ByteArrayInputStream(
                exporter.export(markdown, ArtifactExporter.Format.DOCX)))) {
            assertEquals(11, docx.getParagraphs().getFirst().getRuns().getFirst().getFontSizeAsDouble());
            assertEquals(1, docx.getTables().getFirst().getNumberOfRows());
        }
    }
}
