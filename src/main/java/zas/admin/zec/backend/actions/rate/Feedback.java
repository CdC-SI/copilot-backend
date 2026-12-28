package zas.admin.zec.backend.actions.rate;

import jakarta.annotation.Nullable;
import jakarta.validation.constraints.Size;
import zas.admin.zec.backend.persistence.entity.FeedbackCategory;

/**
 * Feedback sur une réponse du chat. Sans {@code segment}, il porte sur la réponse entière et remplace le précédent ;
 * avec, il porte sur ce passage et s'ajoute aux autres.
 */
public record Feedback(
        String conversationId,
        String messageId,
        boolean isPositive,
        @Nullable String comment,
        @Nullable String question,
        @Nullable String answer,
        @Nullable FeedbackCategory category,
        @Nullable @Size(max = TranslationFeedback.MAX_TEXT) String segment,
        @Nullable Integer segmentOffset,
        @Nullable @Size(max = TranslationFeedback.MAX_TEXT) String sentence) {
}
