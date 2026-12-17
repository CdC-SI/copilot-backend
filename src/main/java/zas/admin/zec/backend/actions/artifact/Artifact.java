package zas.admin.zec.backend.actions.artifact;

import java.time.Instant;
import java.util.UUID;

/**
 * Artefact d'une conversation (F4a) : production de ZIA, modifiable par ZIA et par l'utilisateur. Types :
 * {@link #DOCUMENT} (contenu Markdown) et {@link #PRESENTATION} (plan JSON, F24a). Une seule version courante.
 */
public record Artifact(
        UUID id,
        String userId,
        String conversationId,
        String type,
        String title,
        String content,
        Instant createdAt,
        Instant updatedAt
) {

    /** Document (courrier, note, décision) au format Markdown. */
    public static final String DOCUMENT = "document";
    /** Présentation PowerPoint : plan JSON des diapositives ({@link Presentation}). */
    public static final String PRESENTATION = "presentation";
}
