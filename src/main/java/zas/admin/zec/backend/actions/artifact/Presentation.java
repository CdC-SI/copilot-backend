package zas.admin.zec.backend.actions.artifact;

import com.fasterxml.jackson.annotation.JsonInclude;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Plan d'une présentation (F24a), contenu JSON d'un artefact {@link Artifact#PRESENTATION} : la suite des
 * diapositives, rendue dans le modèle PowerPoint officiel par {@link PresentationRenderer}. Une puce de niveau inférieur
 * est précédée de deux espaces par niveau (deux sous-niveaux au plus).
 */
@JsonInclude(JsonInclude.Include.NON_EMPTY)
public record Presentation(List<Slide> slides) {

    public static final String TITLE = "title";
    public static final String CONTENT = "content";
    public static final String TWO_COLUMNS = "two_columns";
    static final int MAX_SLIDES = 30;
    static final int MAX_BULLETS = 12;
    static final int MAX_TEXT_LENGTH = 300;
    static final int MAX_NOTES_LENGTH = 3000;
    static final int MAX_LEVEL = 2;

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final Pattern BULLET = Pattern.compile("^( *+)(?:[-•*] ++)*+(.*)$");

    /**
     * Diapositive : {@code title} (titre et sous-titre), {@code content} (titre et puces) ou {@code two_columns} (titre,
     * puces et seconde colonne). Notes de l'orateur facultatives.
     */
    @JsonInclude(JsonInclude.Include.NON_EMPTY)
    public record Slide(String layout, String title, String subtitle, List<String> bullets, List<String> secondColumn,
                        String notes) {}

    /** @throws ArtifactException plan illisible ou invalide (avec le numéro de la diapositive en cause) */
    public static Presentation parse(String json) {
        Presentation presentation;
        try {
            presentation = JSON.readValue(json, Presentation.class);
        } catch (JacksonException e) {
            throw ArtifactException.invalid("Plan de présentation illisible (JSON attendu : {\"slides\": [...]}).");
        }
        return presentation == null ? new Presentation(null).normalized() : presentation.normalized();
    }

    public String toJson() {
        return JSON.writeValueAsString(this);
    }

    /**
     * Plan validé et nettoyé : textes sans espaces superflus, puces vides retirées, marqueurs de puce (« - », « • »)
     * retirés, niveaux ramenés à deux espaces par niveau.
     *
     * @throws ArtifactException plan vide, trop long ou diapositive invalide
     */
    public Presentation normalized() {
        if (slides == null || slides.isEmpty()) {
            throw ArtifactException.invalid("Présentation vide : au moins une diapositive.");
        }
        if (slides.size() > MAX_SLIDES) {
            throw ArtifactException.invalid("Trop de diapositives (%d au plus).".formatted(MAX_SLIDES));
        }
        var normalized = new ArrayList<Slide>(slides.size());
        for (int i = 0; i < slides.size(); i++) {
            normalized.add(normalized(slides.get(i), i + 1));
        }
        return new Presentation(List.copyOf(normalized));
    }

    /** Niveau d'une puce normalisée (0 à {@link #MAX_LEVEL}). */
    public static int level(String bullet) {
        int spaces = 0;
        while (spaces < bullet.length() && bullet.charAt(spaces) == ' ') {
            spaces++;
        }
        return Math.min(spaces / 2, MAX_LEVEL);
    }

    private static Slide normalized(Slide slide, int number) {
        if (slide == null) {
            throw invalid(number, "diapositive vide.");
        }
        var layout = slide.layout() == null || slide.layout().isBlank()
                ? CONTENT : slide.layout().strip().toLowerCase(Locale.ROOT);
        var title = text(slide.title(), number, "titre");
        if (title.isEmpty()) {
            throw invalid(number, "titre vide.");
        }
        var subtitle = text(slide.subtitle(), number, "sous-titre");
        var bullets = bullets(slide.bullets(), number);
        var secondColumn = bullets(slide.secondColumn(), number);
        var notes = slide.notes() == null ? "" : slide.notes().strip();
        if (notes.length() > MAX_NOTES_LENGTH) {
            throw invalid(number, "notes trop longues (%d caractères au plus).".formatted(MAX_NOTES_LENGTH));
        }
        switch (layout) {
            case TITLE -> {
                if (!bullets.isEmpty() || !secondColumn.isEmpty()) {
                    throw invalid(number, "la mise en page title n'a pas de puces (utilisez content).");
                }
            }
            case CONTENT -> {
                if (!subtitle.isEmpty() || !secondColumn.isEmpty()) {
                    throw invalid(number, "la mise en page content n'a ni sous-titre ni seconde colonne.");
                }
            }
            case TWO_COLUMNS -> {
                if (!subtitle.isEmpty() || bullets.isEmpty() || secondColumn.isEmpty()) {
                    throw invalid(number, "la mise en page two_columns demande bullets et secondColumn, "
                            + "sans sous-titre.");
                }
            }
            default -> throw invalid(number, "mise en page inconnue « %s » (title, content ou two_columns)."
                    .formatted(layout));
        }
        return new Slide(layout, title, subtitle, bullets, secondColumn, notes);
    }

    private static List<String> bullets(List<String> bullets, int number) {
        if (bullets == null) {
            return List.of();
        }
        var normalized = new ArrayList<String>();
        for (var bullet : bullets) {
            var matcher = BULLET.matcher(bullet == null ? "" : bullet.replaceAll("\\t|\\R", " "));
            matcher.matches();
            var text = text(matcher.group(2), number, "puce");
            if (!text.isEmpty()) {
                normalized.add("  ".repeat(Math.min(matcher.group(1).length() / 2, MAX_LEVEL)) + text);
            }
        }
        if (normalized.size() > MAX_BULLETS) {
            throw invalid(number, "trop de puces dans une colonne (%d au plus).".formatted(MAX_BULLETS));
        }
        return List.copyOf(normalized);
    }

    private static String text(String text, int number, String field) {
        var stripped = text == null ? "" : text.strip();
        if (stripped.length() > MAX_TEXT_LENGTH) {
            throw invalid(number, "%s trop long (%d caractères au plus).".formatted(field, MAX_TEXT_LENGTH));
        }
        return stripped;
    }

    /** Erreur d'un numéro de diapositive hors de 1 à {@code count}. */
    public static ArtifactException unknownSlide(Integer number, int count) {
        return ArtifactException.invalid("Diapositive n°%s inexistante (1 à %d).".formatted(number, count));
    }

    private static ArtifactException invalid(int number, String detail) {
        return ArtifactException.invalid("Diapositive n°%d : %s".formatted(number, detail));
    }
}
