package zas.admin.zec.backend.actions.artifact;

import org.apache.poi.sl.usermodel.Placeholder;
import org.apache.poi.xslf.usermodel.XMLSlideShow;
import org.apache.poi.xslf.usermodel.XSLFSheet;
import org.apache.poi.xslf.usermodel.XSLFTextShape;
import org.junit.jupiter.api.Test;

import javax.imageio.ImageIO;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.time.Instant;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.*;

/** F24a : rendu d'une présentation dans le modèle officiel (PPTX relu avec POI, aperçu PNG). */
class PresentationRendererTest {

    private static final PresentationRenderer RENDERER = new PresentationRenderer();
    private static final Instant UPDATED = Instant.parse("2026-12-17T23:30:00Z");

    private static Artifact artifact(Presentation presentation) {
        return new Artifact(UUID.randomUUID(), "user", "conv", Artifact.PRESENTATION, "Rente AI\f", presentation
                .normalized().toJson(), UPDATED, UPDATED);
    }

    private static final Artifact DECK = artifact(new Presentation(List.of(
            new Presentation.Slide("title", "Rente AI : nouveautés", null, null, null, null),
            new Presentation.Slide("content", "Points clés", null, List.of("Délai de 30 jours", "  dès la notification"),
                    null, "Insister sur le délai."),
            new Presentation.Slide("two_columns", "Avant / après", null, List.of("Ancien droit"),
                    List.of("Nouveau droit"), null),
            new Presentation.Slide("content", "Questions", null, null, null, null))));

    private static String placeholder(XSLFSheet slide, Placeholder type) {
        return Arrays.stream(slide.getPlaceholders()).filter(shape -> shape.getPlaceholder() == type)
                .map(XSLFTextShape::getText).findFirst().orElse(null);
    }

    @Test
    void pptx_fillsTheTemplateLayouts() throws IOException {
        try (var ppt = new XMLSlideShow(new ByteArrayInputStream(RENDERER.pptx(DECK)))) {
            var slides = ppt.getSlides();
            assertEquals(4, slides.size());
            assertEquals(List.of("Titelfolie", "Titel und Inhalt", "Zwei Inhalte", "Nur Titel"),
                    slides.stream().map(slide -> slide.getSlideLayout().getName()).toList());

            var title = slides.get(0);
            assertEquals("Rente AI : nouveautés", title.getPlaceholder(0).getText());
            assertEquals("18.12.2026", title.getPlaceholder(1).getText());

            var content = slides.get(1);
            assertEquals("Points clés", content.getPlaceholder(0).getText());
            var paragraphs = content.getPlaceholder(1).getTextParagraphs();
            assertEquals(List.of("Délai de 30 jours", "dès la notification"),
                    paragraphs.stream().map(paragraph -> paragraph.getText()).toList());
            assertEquals(List.of(0, 1), paragraphs.stream().map(paragraph -> paragraph.getIndentLevel()).toList());
            assertEquals("Insister sur le délai.", placeholder(content.getNotes(), Placeholder.BODY));
            assertNull(slides.get(0).getNotes());

            assertEquals("Nouveau droit", slides.get(2).getPlaceholder(2).getText());
            for (var slide : slides) {
                var ids = slide.getShapes().stream().map(shape -> shape.getShapeId()).toList();
                assertEquals(ids.size(), ids.stream().distinct().count(), "identifiants de formes uniques");
            }
            assertNull(placeholder(title, Placeholder.FOOTER), "pas de pied de page sur la diapositive de titre");
            for (var slide : slides.subList(1, slides.size())) {
                assertEquals("Rente AI / 18.12.2026", placeholder(slide, Placeholder.FOOTER));
                assertNotNull(placeholder(slide, Placeholder.SLIDE_NUMBER));
            }
        }
    }

    @Test
    void png_rendersOneSlide_orRefusesAnUnknownNumber() throws IOException {
        var image = ImageIO.read(new ByteArrayInputStream(RENDERER.png(DECK, 2)));

        assertEquals(PresentationRenderer.PREVIEW_WIDTH, image.getWidth());
        assertEquals(720, image.getHeight());
        assertEquals("Diapositive n°5 inexistante (1 à 4).",
                assertThrows(ArtifactException.class, () -> RENDERER.png(DECK, 5)).detail());
        assertThrows(ArtifactException.class, () -> RENDERER.png(DECK, 0));
    }
}
