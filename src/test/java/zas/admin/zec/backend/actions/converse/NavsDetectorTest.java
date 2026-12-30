package zas.admin.zec.backend.actions.converse;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import zas.admin.zec.backend.actions.converse.NavsDetector.DetectedNavs;

import java.util.List;
import java.util.Optional;
import java.util.stream.IntStream;

import static org.junit.jupiter.api.Assertions.*;

/** F9a : détection des NAVS écrits dans la question et bloc {@code <detected_navs>}. */
class NavsDetectorTest {

    @ParameterizedTest
    @ValueSource(strings = {
            "Documents de 756.1234.5678.97 ?",
            "Documents de 7561234567897",
            "756 1234 5678 97 : dossier",
            "NAVS:756-1234-5678-97.",
            "(756.1234.5678.97)",
            "756\u00A01234\u00A05678\u00A097",
            "756.12345678.97"
    })
    void recognisesTheUsualFormats(String text) {
        assertEquals(List.of(new DetectedNavs("756.1234.5678.97", true)), NavsDetector.detect(text));
    }

    @ParameterizedTest
    @ValueSource(strings = {
            "",
            "Quelle rente pour 1950 ?",
            "7551234567897",
            "75612345678970",
            "17561234567897",
            "1.756.1234.5678.97",
            "756.1234.5678.97.5",
            "756.1234.5678.9",
            "756..1234.5678.97"
    })
    void ignoresWhatIsNotANavs(String text) {
        assertEquals(List.of(), NavsDetector.detect(text));
    }

    @Test
    void nullTextHasNoNavs() {
        assertEquals(List.of(), NavsDetector.detect(null));
        assertEquals("", NavsDetector.render(null));
    }

    @Test
    void flagsAWrongCheckDigit_andDeduplicatesInOrderOfAppearance() {
        var detected = NavsDetector.detect(
                "Comparer 756.9217.0769.80, 756.1234.5678.97 et 7569217076980 avec 756.9217.0769.85");

        assertEquals(List.of(new DetectedNavs("756.9217.0769.80", false), new DetectedNavs("756.1234.5678.97", true),
                new DetectedNavs("756.9217.0769.85", true)), detected);
    }

    @Test
    void checkDigitFollowsEan13() {
        assertTrue(NavsDetector.hasValidCheckDigit("7569217076985"));
        assertTrue(NavsDetector.hasValidCheckDigit("7560000000002"));
        assertFalse(NavsDetector.hasValidCheckDigit("7569217076984"));
    }

    @Test
    void numberOfAnnouncedNavsIsBounded() {
        String text = String.join(" ", IntStream.range(0, NavsDetector.MAX_NAVS + 5)
                .mapToObj(i -> "756.0000.%04d.00".formatted(i)).toList());

        assertEquals(NavsDetector.MAX_NAVS, NavsDetector.detect(text).size());
    }

    @Test
    void rendersTheBlock_orNothingWithoutNavs() {
        assertEquals("""
                <detected_navs>
                - navs="756.1234.5678.97"; status=valid
                - navs="756.9217.0769.80"; status=invalid
                </detected_navs>""", NavsDetector.render("756.1234.5678.97 et 756.9217.0769.80"));
        assertEquals("", NavsDetector.render("Bonjour"));
    }

    /** F9c : NAVS saisi seul, séparateurs quelconques ; clé ou format invalide : vide. */
    @Test
    void parsesASingleNavsWithAnySeparators() {
        assertEquals(Optional.of("756.1234.5678.97"), NavsDetector.parse(" 756.1234.5678.97 "));
        assertEquals(Optional.of("756.1234.5678.97"), NavsDetector.parse("7561234567897"));
        assertEquals(Optional.of("756.1234.5678.97"), NavsDetector.parse("75612-3456 78.97"));
        assertEquals(Optional.empty(), NavsDetector.parse("756.9217.0769.80"));
        assertEquals(Optional.empty(), NavsDetector.parse("755.1234.5678.97"));
        assertEquals(Optional.empty(), NavsDetector.parse("756.1234.5678.97 x"));
        assertEquals(Optional.empty(), NavsDetector.parse(null));
    }
}
