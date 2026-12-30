package zas.admin.zec.backend.actions.analyze;

import org.springframework.data.domain.PageRequest;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import zas.admin.zec.backend.actions.analyze.FeedbackDTO.*;
import zas.admin.zec.backend.actions.converse.ConversationService;
import zas.admin.zec.backend.actions.converse.Source;
import zas.admin.zec.backend.persistence.entity.AbstractFeedbackEntity;
import zas.admin.zec.backend.persistence.entity.FeedbackCategory;
import zas.admin.zec.backend.persistence.entity.FeedbackStatus;
import zas.admin.zec.backend.persistence.entity.FeedbackType;
import zas.admin.zec.backend.persistence.entity.MessageFeedbackEntity;
import zas.admin.zec.backend.persistence.entity.SourceFeedbackEntity;
import zas.admin.zec.backend.persistence.repository.MessageFeedbackRepository;
import zas.admin.zec.backend.persistence.repository.SourceFeedbackRepository;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.stream.Collectors;

@Service
public class FeedbackQueryService {

    private final MessageFeedbackRepository msgRepo;
    private final SourceFeedbackRepository srcRepo;
    private final ConversationService conversationService;
    private final DocumentCatalogService docCatalog;

    public FeedbackQueryService(MessageFeedbackRepository msgRepo,
                                SourceFeedbackRepository srcRepo,
                                ConversationService conversationService,
                                DocumentCatalogService docCatalog) {

        this.msgRepo = msgRepo;
        this.srcRepo = srcRepo;
        this.conversationService = conversationService;
        this.docCatalog = docCatalog;
    }

    public record TimeWindow(LocalDateTime start, LocalDateTime end) {}
    public TimeWindow window(String range) {
        LocalDateTime end = LocalDateTime.now();
        LocalDateTime start;
        if (range == null || range.isBlank() || "30d".equals(range)) start = end.minusDays(30);
        else if ("7d".equals(range)) start = end.minusDays(7);
        else if ("90d".equals(range)) start = end.minusDays(90);
        else start = LocalDateTime.of(1970, 1, 1, 0, 0);
        return new TimeWindow(start, end);
    }

    public List<MessageFeedback> listMessages(String range, boolean includeDetails, FeedbackStatus status,
                                              FeedbackCategory category, FeedbackType type) {
        TimeWindow w = window(range);
        return msgRepo.search(type, w.start(), w.end(), status, category)
                .stream()
                .map(m -> toMessageDTO(m, includeDetails))
                .toList();
    }

    public List<FeedbackDTO.SourceFeedback> listSources(String range, FeedbackStatus status, FeedbackCategory category) {
        TimeWindow w = window(range);
        return srcRepo.findByTimestampBetween(w.start(), w.end()).stream()
                .filter(s -> status == null || s.getStatus() == status)
                .filter(s -> category == null || s.getCategory() == category)
                .map(this::toSourceDTO)
                .toList();
    }

    /** Chiffres d'un type de feedback ; les feedbacks de source ne comptent qu'avec les réponses (ANSWER). */
    public Stats stats(String range, FeedbackType type) {
        TimeWindow w = window(range);
        boolean answers = type == FeedbackType.ANSWER;
        long total = msgRepo.countByFeedbackTypeAndTimestampBetween(type, w.start(), w.end());
        long positive = msgRepo.countByFeedbackTypeAndTimestampBetweenAndScore(type, w.start(), w.end(), 1);
        long negative = msgRepo.countByFeedbackTypeAndTimestampBetweenAndScore(type, w.start(), w.end(), -1);
        double rate = total == 0 ? 0d : (double) positive / (double) total;

        var perDay = msgRepo.aggregatePerDay(type.name(), w.start(), w.end()).stream()
                .map(r -> new PerDay(r.getDay().toString(), r.getPositive(), r.getNegative()))
                .toList();

        var topDocs = !answers ? List.<ByDocument>of() : srcRepo.aggregateByDocument(w.start(), w.end(), PageRequest.of(0, 50)).stream()
                .map(r -> {
                    String title = docCatalog.findById(r.getDocumentId())
                            .map(DocumentCatalogService.Doc::title)
                            .orElse(r.getDocumentId());
                    return new ByDocument(r.getDocumentId(), title, r.getNegatives(), r.getPositives());
                })
                .toList();

        var byStatus = Arrays.stream(FeedbackStatus.values())
                .map(s -> new ByStatus(s,
                        msgRepo.countByFeedbackTypeAndTimestampBetweenAndStatus(type, w.start(), w.end(), s)
                                + (answers ? srcRepo.countByTimestampBetweenAndStatus(w.start(), w.end(), s) : 0)))
                .toList();

        var byCategory = !answers ? List.<ByCategory>of() : Arrays.stream(FeedbackCategory.values())
                .map(c -> new ByCategory(c,
                        msgRepo.countByFeedbackTypeAndTimestampBetweenAndCategory(type, w.start(), w.end(), c)
                                + srcRepo.countByTimestampBetweenAndCategory(w.start(), w.end(), c)))
                .toList();

        return new Stats(total, positive, negative, rate, perDay, topDocs, byStatus, byCategory);
    }

    @Transactional
    public MessageFeedback updateMessageFeedbackStatus(Long id, FeedbackStatus status) {
        var entity = msgRepo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Feedback de message introuvable : " + id));
        entity.setStatus(status);
        msgRepo.save(entity);
        return toMessageDTO(entity, false);
    }

    @Transactional
    public FeedbackDTO.SourceFeedback updateSourceFeedbackStatus(Long id, FeedbackStatus status) {
        var entity = srcRepo.findById(id)
                .orElseThrow(() -> new IllegalArgumentException("Feedback de source introuvable : " + id));
        entity.setStatus(status);
        srcRepo.save(entity);
        return toSourceDTO(entity);
    }

    @Transactional
    public void updateMessageFeedbackStatuses(List<Long> ids, FeedbackStatus status) {
        updateStatuses(msgRepo, ids, status, "Feedbacks de message introuvables : ");
    }

    @Transactional
    public void updateSourceFeedbackStatuses(List<Long> ids, FeedbackStatus status) {
        updateStatuses(srcRepo, ids, status, "Feedbacks de source introuvables : ");
    }

    /** Tout ou rien : un id inconnu lève une exception avant toute modification. */
    private static <E extends AbstractFeedbackEntity> void updateStatuses(JpaRepository<E, Long> repo, List<Long> ids,
                                                                          FeedbackStatus status, String notFound) {
        var distinctIds = Set.copyOf(ids);
        var entities = repo.findAllById(distinctIds);
        if (entities.size() != distinctIds.size()) {
            var found = entities.stream().map(AbstractFeedbackEntity::getId).collect(Collectors.toSet());
            throw new IllegalArgumentException(notFound + distinctIds.stream().filter(id -> !found.contains(id)).sorted().toList());
        }
        entities.forEach(e -> e.setStatus(status));
        repo.saveAll(entities);
    }

    /** Feedbacks à traiter, toutes dates confondues : comptages seuls, aucune ligne chargée. */
    public NewCounts newCounts() {
        long answers = msgRepo.countByFeedbackTypeAndStatusAndSegmentIsNull(FeedbackType.ANSWER, FeedbackStatus.NEW);
        long passages = msgRepo.countByFeedbackTypeAndStatusAndSegmentIsNotNull(FeedbackType.ANSWER, FeedbackStatus.NEW);
        long translations = msgRepo.countByFeedbackTypeAndStatus(FeedbackType.TRANSLATION, FeedbackStatus.NEW);
        long sources = srcRepo.countByStatus(FeedbackStatus.NEW);
        return new NewCounts(answers, passages, translations, sources, answers + passages + translations + sources);
    }

    private MessageFeedback toMessageDTO(MessageFeedbackEntity e, boolean includeDetails) {
        List<Source> sources = List.of();
        if (includeDetails) {
            sources = conversationService.getSourcesByMessageUuid(e.getConversationUuid(), e.getMessageUuid());
        }

        return new MessageFeedback(
                e.getId(), e.getUserUuid(), e.getConversationUuid(), e.getMessageUuid(),
                e.getScore(), e.getComment(), e.getTimestamp().atZone(ZoneId.systemDefault()).toInstant(),
                e.getQuestion(), e.getAnswer(), sources, e.getStatus(), e.getCategory(),
                e.getFeedbackType(), e.getTranslationIndex(), e.getSegment(), e.getSegmentOffset(), e.getSentence(), e.getErrorType(), e.getCorrection(),
                e.getSourceLanguage(), e.getTargetLanguage(), e.getModel(), e.getPromptVersion()
        );
    }

    private SourceFeedback toSourceDTO(SourceFeedbackEntity s) {
        String title = null;
        String url = null;

        var doc = docCatalog.findById(s.getDocumentId());
        if (doc.isPresent()) {
            title = doc.get().title();
            url = doc.get().url();
        }

        return new SourceFeedback(
                s.getId(), s.getUserUuid(), s.getConversationUuid(), s.getMessageUuid(), s.getDocumentId(),
                s.getFeedbackType().name(), s.getComment(), s.getTimestamp().atZone(ZoneId.systemDefault()).toInstant(),
                title, url, s.getQuestion(), s.getAnswer(), s.getStatus(), s.getCategory());
    }
}
