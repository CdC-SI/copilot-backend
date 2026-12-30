package zas.admin.zec.backend.actions.converse;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Numéros AVS (NAVS) écrits par l'utilisateur dans sa question (F9a) : 13 chiffres commençant par 756, compacts
 * ({@code 7561234567897}) ou groupés par points, espaces ou tirets ({@code 756.1234.5678.97}), validés par la clé de
 * contrôle EAN-13. Le bloc {@code <detected_navs>} les annonce à l'agent, qui décide d'appeler l'outil
 * {@code list_insured_documents} ; un numéro à clé invalide est signalé pour que l'agent le fasse vérifier au lieu de
 * l'utiliser.
 */
public final class NavsDetector {

    /** Nombre maximal de numéros annoncés (borne la taille du bloc). */
    static final int MAX_NAVS = 10;

    private static final String SEPARATOR = "[.\\s\\u00A0\\u202F-]?";
    private static final Pattern SEPARATORS = Pattern.compile("[.\\s\\u00A0\\u202F-]");
    private static final Pattern DIGITS = Pattern.compile("756\\d{10}");
    private static final Pattern CANDIDATE = Pattern.compile(
            "(?<![\\d.])756" + SEPARATOR + "(\\d{4})" + SEPARATOR + "(\\d{4})" + SEPARATOR + "(\\d{2})(?!\\.?\\d)");

    /** Numéro détecté, formaté {@code 756.XXXX.XXXX.XX}. */
    record DetectedNavs(String navs, boolean valid) {}

    private NavsDetector() {}

    /** Numéros distincts de {@code text}, dans l'ordre d'apparition (au plus {@link #MAX_NAVS}). */
    static List<DetectedNavs> detect(String text) {
        if (text == null || text.isEmpty()) {
            return List.of();
        }
        Map<String, DetectedNavs> found = new LinkedHashMap<>();
        Matcher matcher = CANDIDATE.matcher(text);
        while (matcher.find() && found.size() < MAX_NAVS) {
            String digits = "756" + matcher.group(1) + matcher.group(2) + matcher.group(3);
            found.computeIfAbsent(digits, d -> new DetectedNavs(format(d), hasValidCheckDigit(d)));
        }
        return List.copyOf(found.values());
    }

    /**
     * NAVS saisi seul (F9c), séparateurs quelconques (points, espaces, tirets) : formaté {@code 756.XXXX.XXXX.XX} s'il
     * compte 13 chiffres commençant par 756 avec une clé de contrôle valide, vide sinon.
     */
    public static Optional<String> parse(String value) {
        if (value == null) {
            return Optional.empty();
        }
        String digits = SEPARATORS.matcher(value).replaceAll("");
        return DIGITS.matcher(digits).matches() && hasValidCheckDigit(digits)
                ? Optional.of(format(digits))
                : Optional.empty();
    }

    /** Bloc {@code <detected_navs>} des numéros de {@code text}, vide s'il n'y en a aucun. */
    static String render(String text) {
        List<DetectedNavs> detected = detect(text);
        if (detected.isEmpty()) {
            return "";
        }
        List<String> lines = new ArrayList<>();
        lines.add("<detected_navs>");
        for (DetectedNavs navs : detected) {
            lines.add("- navs=\"" + navs.navs() + "\"; status=" + (navs.valid() ? "valid" : "invalid"));
        }
        lines.add("</detected_navs>");
        return String.join("\n", lines);
    }

    /** Clé EAN-13 : poids 1 et 3 alternés sur les 12 premiers chiffres. */
    static boolean hasValidCheckDigit(String digits) {
        int sum = 0;
        for (int i = 0; i < 12; i++) {
            sum += (digits.charAt(i) - '0') * (i % 2 == 0 ? 1 : 3);
        }
        return (10 - sum % 10) % 10 == digits.charAt(12) - '0';
    }

    private static String format(String digits) {
        return digits.substring(0, 3) + '.' + digits.substring(3, 7) + '.' + digits.substring(7, 11) + '.'
                + digits.substring(11);
    }
}
