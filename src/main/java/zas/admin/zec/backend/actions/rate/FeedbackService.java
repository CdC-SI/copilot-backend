package zas.admin.zec.backend.actions.rate;

import org.springframework.stereotype.Service;
import zas.admin.zec.backend.persistence.entity.AbstractFeedbackEntity;
import zas.admin.zec.backend.persistence.entity.FeedbackStatus;
import zas.admin.zec.backend.persistence.entity.FeedbackType;
import zas.admin.zec.backend.persistence.entity.MessageFeedbackEntity;
import zas.admin.zec.backend.persistence.entity.SourceFeedbackEntity;
import zas.admin.zec.backend.persistence.repository.ConversationRepository;
import zas.admin.zec.backend.persistence.repository.MessageFeedbackRepository;
import zas.admin.zec.backend.persistence.repository.SourceFeedbackRepository;

import java.time.LocalDateTime;
import java.util.List;
import java.util.Map;

import static zas.admin.zec.backend.persistence.entity.SourceFeedbackEntity.FeedbackType.NEGATIVE;
import static zas.admin.zec.backend.persistence.entity.SourceFeedbackEntity.FeedbackType.POSITIVE;

@Service
public class FeedbackService {
    private final MessageFeedbackRepository messageFeedbackRepository;
    private final SourceFeedbackRepository sourceFeedbackRepository;
    private final FeedbackNotificationService notificationService;
    private final ConversationRepository conversationRepository;

    public FeedbackService(MessageFeedbackRepository messageFeedbackRepository,
                            SourceFeedbackRepository sourceFeedbackRepository,
                            FeedbackNotificationService notificationService,
                            ConversationRepository conversationRepository) {
        this.messageFeedbackRepository = messageFeedbackRepository;
        this.sourceFeedbackRepository = sourceFeedbackRepository;
        this.notificationService = notificationService;
        this.conversationRepository = conversationRepository;
    }

    /** Sans passage : remplace le feedback de l'utilisateur sur la réponse entière ; avec : ajoute une ligne. */
    public void sendFeedback(String userId, Feedback feedback) {
        if (feedback.segment() != null) {
            createFeedback(userId, feedback);
            return;
        }
        messageFeedbackRepository.findFirstByUserUuidAndConversationUuidAndMessageUuidAndFeedbackTypeAndSegmentIsNullOrderByIdDesc(
                        userId, feedback.conversationId(), feedback.messageId(), FeedbackType.ANSWER)
                .ifPresentOrElse(
                        messageFeedback -> updateFeedback(messageFeedback, feedback),
                        () -> createFeedback(userId, feedback));

    }

    /**
     * Feedback sur une traduction de zia-translation : texte source, traduction et métadonnées repris de
     * {@code chat_history.translation_meta}. Même règle que les réponses : sans passage, remplace ; avec, ajoute.
     *
     * @throws TranslationNotFoundException message absent pour cet utilisateur, ou sans traduction
     */
    public void sendFeedback(String userId, TranslationFeedback feedback) {
        List<Map<String, Object>> translations = findTranslations(userId, feedback);
        int index = translationIndex(translations, feedback);
        Map<String, Object> translation = translations.get(index);
        MessageFeedbackEntity entity = feedback.segment() == null
                ? messageFeedbackRepository.findFirstByUserUuidAndConversationUuidAndMessageUuidAndFeedbackTypeAndTranslationIndexAndSegmentIsNullOrderByIdDesc(
                        userId, feedback.conversationId(), feedback.messageId(), FeedbackType.TRANSLATION, index)
                        .orElseGet(MessageFeedbackEntity::new)
                : new MessageFeedbackEntity();
        entity.setUserUuid(userId);
        entity.setConversationUuid(feedback.conversationId());
        entity.setMessageUuid(feedback.messageId());
        entity.setFeedbackType(FeedbackType.TRANSLATION);
        entity.setTranslationIndex(index);
        entity.setScore(feedback.isPositive() ? 1 : -1);
        entity.setComment(feedback.comment());
        entity.setTimestamp(LocalDateTime.now());
        entity.setStatus(FeedbackStatus.NEW);
        entity.setSegment(feedback.segment());
        entity.setSegmentOffset(feedback.segmentOffset());
        entity.setSentence(feedback.sentence());
        entity.setErrorType(feedback.errorType());
        entity.setCorrection(feedback.correction());
        entity.setQuestion(text(translation.get("sourceText")));
        entity.setAnswer(text(translation.get("translatedText")));
        Map<?, ?> metadata = translation.get("metadata") instanceof Map<?, ?> m ? m : Map.of();
        entity.setSourceLanguage(text(metadata.get("sourceLanguage")));
        entity.setTargetLanguage(text(metadata.get("targetLanguage")));
        entity.setModel(text(metadata.get("model")));
        entity.setPromptName(text(metadata.get("promptName")));
        entity.setPromptVersion(text(metadata.get("promptVersion")));

        messageFeedbackRepository.save(entity);
        notifyIfNegative(entity);
    }

    private List<Map<String, Object>> findTranslations(String userId, TranslationFeedback feedback) {
        return conversationRepository
                .findByConversationIdAndMessageId(feedback.conversationId(), feedback.messageId())
                .filter(message -> userId.equals(message.getUserId()))
                .map(message -> message.getTranslationMeta())
                .filter(items -> !items.isEmpty())
                .orElseThrow(() -> new TranslationNotFoundException(feedback.conversationId(), feedback.messageId()));
    }

    /** Le rang indiqué par le client, validé ; sans rang, seule l'unique traduction du message est sans ambiguïté. */
    private static int translationIndex(List<Map<String, Object>> translations, TranslationFeedback feedback) {
        Integer index = feedback.translationIndex();
        if (index == null ? translations.size() == 1 : index < translations.size()) {
            return index == null ? 0 : index;
        }
        throw new TranslationNotFoundException(feedback.conversationId(), feedback.messageId());
    }

    private static String text(Object value) {
        return value instanceof String s ? s : null;
    }

    public void sendFeedback(String userId, SourceFeedback feedback) {
        sourceFeedbackRepository.findByUserUuidAndConversationUuidAndMessageUuidAndDocumentId(
                        userId, feedback.conversationId(), feedback.messageId(), feedback.documentId())
                .ifPresentOrElse(
                        entity -> updateFeedback(entity, feedback),
                        () -> createFeedback(userId, feedback));
    }

    private void updateFeedback(MessageFeedbackEntity toUpdate, Feedback feedback) {
        toUpdate.setScore(feedback.isPositive() ? 1 : -1);
        toUpdate.setComment(feedback.comment());
        toUpdate.setTimestamp(LocalDateTime.now());
        toUpdate.setCategory(feedback.category());
        toUpdate.setStatus(FeedbackStatus.NEW);

        messageFeedbackRepository.save(toUpdate);
        notifyIfNegative(toUpdate);
    }

    private void updateFeedback(SourceFeedbackEntity toUpdate, SourceFeedback feedback) {
        toUpdate.setFeedbackType(feedback.isPositive() ? POSITIVE : NEGATIVE);
        toUpdate.setComment(feedback.comment());
        toUpdate.setTimestamp(LocalDateTime.now());
        toUpdate.setCategory(feedback.category());
        toUpdate.setStatus(FeedbackStatus.NEW);

        sourceFeedbackRepository.save(toUpdate);
        notifyIfNegative(toUpdate);
    }

    private void createFeedback(String userId, Feedback feedback) {
        var messageFeedback = new MessageFeedbackEntity();
        messageFeedback.setUserUuid(userId);
        messageFeedback.setConversationUuid(feedback.conversationId());
        messageFeedback.setMessageUuid(feedback.messageId());
        messageFeedback.setScore(feedback.isPositive() ? 1 : -1);
        messageFeedback.setComment(feedback.comment());
        messageFeedback.setTimestamp(LocalDateTime.now());
        messageFeedback.setQuestion(feedback.question());
        messageFeedback.setAnswer(feedback.answer());
        messageFeedback.setCategory(feedback.category());
        messageFeedback.setSegment(feedback.segment());
        messageFeedback.setSegmentOffset(feedback.segmentOffset());
        messageFeedback.setSentence(feedback.sentence());

        messageFeedbackRepository.save(messageFeedback);
        notifyIfNegative(messageFeedback);
    }

    private void createFeedback(String userId, SourceFeedback feedback) {
        var sourceFeedback = new SourceFeedbackEntity();
        sourceFeedback.setUserUuid(userId);
        sourceFeedback.setConversationUuid(feedback.conversationId());
        sourceFeedback.setMessageUuid(feedback.messageId());
        sourceFeedback.setDocumentId(feedback.documentId());
        sourceFeedback.setFeedbackType(feedback.isPositive() ? POSITIVE : NEGATIVE);
        sourceFeedback.setComment(feedback.comment());
        sourceFeedback.setTimestamp(LocalDateTime.now());
        sourceFeedback.setQuestion(feedback.question());
        sourceFeedback.setAnswer(feedback.answer());
        sourceFeedback.setCategory(feedback.category());

        sourceFeedbackRepository.save(sourceFeedback);
        notifyIfNegative(sourceFeedback);
    }

    private void notifyIfNegative(AbstractFeedbackEntity feedback) {
        if (feedback.isNegative()) {
            notificationService.notifyNegativeFeedback(feedback);
        }
    }

    public List<SourceFeedback> getFeedbacks(String userUuid, String conversationId, String messageId) {
        return sourceFeedbackRepository.findByUserUuidAndConversationUuidAndMessageUuid(userUuid, conversationId, messageId)
                .stream()
                .map(entity -> new SourceFeedback(
                        entity.getConversationUuid(),
                        entity.getMessageUuid(),
                        entity.getDocumentId(),
                        entity.getFeedbackType() == POSITIVE,
                        entity.getComment(),
                        entity.getQuestion(),
                        entity.getAnswer(),
                        entity.getCategory()))
                .toList();
    }
}

