package zas.admin.zec.backend.actions.analyze;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import zas.admin.zec.backend.actions.converse.Source;
import zas.admin.zec.backend.persistence.entity.FeedbackCategory;
import zas.admin.zec.backend.persistence.entity.FeedbackStatus;
import zas.admin.zec.backend.persistence.entity.FeedbackType;
import zas.admin.zec.backend.persistence.entity.TranslationErrorType;

import java.time.Instant;
import java.util.List;

public class FeedbackDTO {
    // --- Message feedback ---
    public record MessageFeedback(
            Long id,
            String userUuid,
            String conversationUuid,
            String messageUuid,
            int score,
            String comment,
            Instant timestamp,

            // optional enriched fields
            String question,
            String answer,
            List<Source> sources,
            FeedbackStatus status,
            FeedbackCategory category,

            // passage and translation fields (null for a whole-answer feedback)
            FeedbackType feedbackType,
            Integer translationIndex, // rang de la traduction notée dans le message (null hors traduction)
            String segment,
            Integer segmentOffset, // position du passage dans sentence (départage les occurrences répétées)
            String sentence,
            TranslationErrorType errorType,
            String correction,
            String sourceLanguage,
            String targetLanguage,
            String model,
            String promptVersion
    ) {}

    // --- Source feedback row ---
    public record SourceFeedback(
            Long id,
            String userUuid,
            String conversationUuid,
            String messageUuid,
            String documentId,
            String feedbackType, // POSITIVE | NEGATIVE
            String comment,
            Instant timestamp,

            // optional enrichment
            String documentTitle,
            String documentUrl,
            String question,
            String answer,
            FeedbackStatus status,
            FeedbackCategory category
    ) {}

    // --- Stats ---
    public record Stats(
            long total,
            long positive,
            long negative,
            double positiveRate,
            List<PerDay> perDay,
            List<ByDocument> byDocument,
            List<ByStatus> byStatus,
            List<ByCategory> byCategory
    ) {}

    public record PerDay(String date, long positive, long negative) {}
    public record ByDocument(String documentId, String title, long negatives, long positives) {}
    public record ByStatus(FeedbackStatus status, long count) {}
    public record ByCategory(FeedbackCategory category, long count) {}

    // --- Status update request ---
    public record StatusUpdateRequest(FeedbackStatus status) {}

    /** Statut en lot : tout ou rien, ids dédoublonnés. */
    public record BulkStatusUpdateRequest(@NotEmpty @Size(max = 500) List<@NotNull Long> ids,
                                          @NotNull FeedbackStatus status) {}

    /** Feedbacks à traiter (statut NEW), toutes dates confondues. */
    public record NewCounts(long answers, long passages, long translations, long sources, long total) {}
}

