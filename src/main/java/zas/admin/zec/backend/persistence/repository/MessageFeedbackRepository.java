package zas.admin.zec.backend.persistence.repository;

import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import zas.admin.zec.backend.persistence.entity.FeedbackCategory;
import zas.admin.zec.backend.persistence.entity.FeedbackStatus;
import zas.admin.zec.backend.persistence.entity.FeedbackType;
import zas.admin.zec.backend.persistence.entity.MessageFeedbackEntity;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Optional;

public interface MessageFeedbackRepository extends JpaRepository<MessageFeedbackEntity, Long> {
    /** Feedback sur le message entier (sans passage) : un seul par utilisateur, message et type. */
    Optional<MessageFeedbackEntity> findFirstByUserUuidAndConversationUuidAndMessageUuidAndFeedbackTypeAndSegmentIsNullOrderByIdDesc(
            String userUuid, String conversationUuid, String messageUuid, FeedbackType feedbackType);

    /** Idem pour une traduction précise du message (rang dans {@code translation_meta}). */
    Optional<MessageFeedbackEntity> findFirstByUserUuidAndConversationUuidAndMessageUuidAndFeedbackTypeAndTranslationIndexAndSegmentIsNullOrderByIdDesc(
            String userUuid, String conversationUuid, String messageUuid, FeedbackType feedbackType, Integer translationIndex);

    /** Liste de l'admin : type, statut et catégorie filtrés en base (null = pas de filtre), du plus récent au plus ancien. */
    @Query("""
        select m from MessageFeedbackEntity m
        where m.feedbackType = :type and m.timestamp >= :start and m.timestamp <= :end
          and (:status is null or m.status = :status)
          and (:category is null or m.category = :category)
        order by m.timestamp desc
        """)
    List<MessageFeedbackEntity> search(@Param("type") FeedbackType type, @Param("start") LocalDateTime start,
                                       @Param("end") LocalDateTime end, @Param("status") FeedbackStatus status,
                                       @Param("category") FeedbackCategory category);

    List<MessageFeedbackEntity> findByTimestampBetweenAndStatus(LocalDateTime start, LocalDateTime end, FeedbackStatus status);

    long countByTimestampBetween(LocalDateTime start, LocalDateTime end);

    long countByFeedbackTypeAndTimestampBetween(FeedbackType type, LocalDateTime start, LocalDateTime end);

    long countByFeedbackTypeAndTimestampBetweenAndScore(FeedbackType type, LocalDateTime start, LocalDateTime end, Integer score);

    long countByFeedbackTypeAndTimestampBetweenAndStatus(FeedbackType type, LocalDateTime start, LocalDateTime end, FeedbackStatus status);

    long countByFeedbackTypeAndTimestampBetweenAndCategory(FeedbackType type, LocalDateTime start, LocalDateTime end, FeedbackCategory category);

    long countByTimestampBetweenAndStatus(LocalDateTime start, LocalDateTime end, FeedbackStatus status);

    long countByTimestampBetweenAndCategory(LocalDateTime start, LocalDateTime end, FeedbackCategory category);

    /** Compteurs « à traiter » (F33), toutes dates confondues : réponse entière, passage, traduction. */
    long countByFeedbackTypeAndStatusAndSegmentIsNull(FeedbackType type, FeedbackStatus status);

    long countByFeedbackTypeAndStatusAndSegmentIsNotNull(FeedbackType type, FeedbackStatus status);

    long countByFeedbackTypeAndStatus(FeedbackType type, FeedbackStatus status);

    @Query(value = """
        select cast(cf.timestamp as date) as day,
            sum(case when cf.score = 1 then 1 else 0 end) as positive,
            sum(case when cf.score = -1 then 1 else 0 end) as negative
        from chat_feedback cf
        where cf.feedback_type = :type and cf.timestamp >= :start and cf.timestamp < :end
        group by day
        order by day
        """, nativeQuery = true)
    List<DailyCountRow> aggregatePerDay(@Param("type") String type, @Param("start") LocalDateTime start, @Param("end") LocalDateTime end);

    interface DailyCountRow { java.time.LocalDate getDay(); long getPositive(); long getNegative(); }
}
