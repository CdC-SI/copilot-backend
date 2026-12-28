package zas.admin.zec.backend.actions.rate;

import jakarta.annotation.Nullable;
import jakarta.validation.constraints.AssertTrue;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;
import zas.admin.zec.backend.persistence.entity.TranslationErrorType;

/**
 * Feedback sur une traduction de zia-translation contenue dans une réponse du chat. 👍 : commentaire, sur la traduction
 * entière ou sur un passage ; 👎 : une erreur sur un passage ({@code segment} et {@code errorType} requis).
 * {@code translationIndex} : rang de la traduction dans {@code translation_meta} du message ; facultatif seulement si
 * le message n'en a qu'une. Le texte source et les métadonnées sont repris de {@code chat_history.translation_meta}, pas du client.
 */
public record TranslationFeedback(
        @NotBlank String conversationId,
        @NotBlank String messageId,
        @Nullable @PositiveOrZero Integer translationIndex,
        boolean isPositive,
        @Nullable @Size(max = MAX_TEXT) String segment,
        @Nullable Integer segmentOffset,
        @Nullable @Size(max = MAX_TEXT) String sentence,
        @Nullable TranslationErrorType errorType,
        @Nullable @Size(max = MAX_TEXT) String correction,
        @Nullable @Size(max = MAX_TEXT) String comment) {

    static final int MAX_TEXT = 2_000;

    /** Une erreur porte sur un passage (fait d'espaces pour une omission) et a un type ; un 👍 n'a ni type ni correction. */
    @AssertTrue
    public boolean isConsistent() {
        return isPositive
                ? errorType == null && correction == null
                : errorType != null && segment != null && !segment.isEmpty();
    }
}
