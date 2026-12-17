package zas.admin.zec.backend.actions.artifact;

import org.junit.jupiter.api.Test;

import java.util.Collections;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;

/** F24a : validation et normalisation du plan d'une présentation. */
class PresentationTest {

    private static Presentation.Slide slide(String layout, String title, String subtitle, List<String> bullets,
                                            List<String> secondColumn) {
        return new Presentation.Slide(layout, title, subtitle, bullets, secondColumn, null);
    }

    private static String refusal(Presentation presentation) {
        return assertThrows(ArtifactException.class, presentation::normalized).detail();
    }

    @Test
    void normalized_cleansTextsAndBulletLevels() {
        var normalized = new Presentation(List.of(
                slide(" TITLE ", " Rente AI ", null, null, null),
                new Presentation.Slide(null, "Points", null,                 List.of("- Un", "  * Deux", "      Trois", "\t", "• Quatre",
                                                "Cinq\u2028et\u0085six"),
                                        null, "  Insister.  "))).normalized();

                        assertEquals(new Presentation.Slide("title", "Rente AI", "", List.of(), List.of(), ""),
                                normalized.slides().get(0));
                        var content = normalized.slides().get(1);
                        assertEquals("content", content.layout());
                        assertEquals(List.of("Un", "  Deux", "    Trois", "Quatre", "Cinq et six"), content.bullets());
                        assertEquals(List.of(0, 1, 2, 0, 0), content.bullets().stream().map(Presentation::level).toList());
        assertEquals("Insister.", content.notes());
    }

    @Test
    void parse_roundTripsTheJson() {
        var presentation = new Presentation(List.of(slide("two_columns", "Avant / après", null, List.of("Ancien"),
                List.of("Nouveau")))).normalized();

        assertEquals(presentation, Presentation.parse(presentation.toJson()));
        var signs = new Presentation(List.of(slide(null, "Écarts", null, List.of("- - 5 %", "-5 %"), null)))
                .normalized();
        assertEquals(List.of("5 %", "-5 %"), signs.slides().getFirst().bullets());
        assertEquals(signs, Presentation.parse(signs.toJson()));
        var markers = new Presentation(List.of(slide(null, "Marqueurs", null, List.of("- ".repeat(10_000) + "Point"),
                null))).normalized();
        assertEquals(List.of("Point"), markers.slides().getFirst().bullets());
        assertEquals("Plan de présentation illisible (JSON attendu : {\"slides\": [...]}).",
                assertThrows(ArtifactException.class, () -> Presentation.parse("# Markdown")).detail());
        assertThrows(ArtifactException.class, () -> Presentation.parse("null"));
    }

    @Test
    void normalized_refusesInvalidPlans() {
        assertEquals("Présentation vide : au moins une diapositive.", refusal(new Presentation(List.of())));
        assertTrue(refusal(new Presentation(Collections.nCopies(Presentation.MAX_SLIDES + 1,
                slide(null, "t", null, null, null)))).startsWith("Trop de diapositives"));
        assertEquals("Diapositive n°1 : diapositive vide.", refusal(new Presentation(Collections.singletonList(null))));
        assertEquals("Diapositive n°1 : titre vide.", refusal(new Presentation(List.of(slide(null, " ", null, null,
                null)))));
        assertTrue(refusal(new Presentation(List.of(slide("chart", "t", null, null, null))))
                .contains("mise en page inconnue « chart »"));
        assertTrue(refusal(new Presentation(List.of(slide("title", "t", null, List.of("x"), null))))
                .contains("pas de puces"));
        assertTrue(refusal(new Presentation(List.of(slide("content", "t", "s", null, null))))
                .contains("ni sous-titre"));
        assertTrue(refusal(new Presentation(List.of(slide("two_columns", "t", null, List.of("x"), null))))
                .contains("bullets et secondColumn"));
        assertTrue(refusal(new Presentation(List.of(slide(null, "t", null,
                Collections.nCopies(Presentation.MAX_BULLETS + 1, "x"), null)))).contains("trop de puces"));
        assertTrue(refusal(new Presentation(List.of(slide(null, "x".repeat(Presentation.MAX_TEXT_LENGTH + 1), null,
                null, null)))).contains("titre trop long"));
        assertTrue(refusal(new Presentation(List.of(new Presentation.Slide(null, "t", null, null, null,
                "x".repeat(Presentation.MAX_NOTES_LENGTH + 1))))).contains("notes trop longues"));
    }
}
