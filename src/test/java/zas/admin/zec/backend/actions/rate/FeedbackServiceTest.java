package zas.admin.zec.backend.actions.rate;

import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.ArgumentCaptor;
import org.mockito.InjectMocks;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import zas.admin.zec.backend.persistence.entity.FeedbackCategory;
import zas.admin.zec.backend.persistence.entity.FeedbackStatus;
import zas.admin.zec.backend.persistence.entity.FeedbackType;
import zas.admin.zec.backend.persistence.entity.MessageEntity;
import zas.admin.zec.backend.persistence.entity.MessageFeedbackEntity;
import zas.admin.zec.backend.persistence.entity.SourceFeedbackEntity;
import zas.admin.zec.backend.persistence.entity.TranslationErrorType;
import zas.admin.zec.backend.persistence.repository.ConversationRepository;
import zas.admin.zec.backend.persistence.repository.MessageFeedbackRepository;
import zas.admin.zec.backend.persistence.repository.SourceFeedbackRepository;

import java.util.List;
import java.util.Map;
import java.util.Optional;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
class FeedbackServiceTest {

    @Mock
    private MessageFeedbackRepository messageFeedbackRepository;
    @Mock
    private SourceFeedbackRepository sourceFeedbackRepository;
    @Mock
    private FeedbackNotificationService notificationService;
    @Mock
    private ConversationRepository conversationRepository;

    @InjectMocks
    private FeedbackService feedbackService;

    @Test
    @DisplayName("sendFeedback creates new message feedback when none exists")
    void sendFeedback_createsNew_whenNoExistingFeedback() {
        Feedback feedback = new Feedback("conv1", "msg1", true, "Great", "Q?", "A.", null, null, null, null);
        when(messageFeedbackRepository.findFirstByUserUuidAndConversationUuidAndMessageUuidAndFeedbackTypeAndSegmentIsNullOrderByIdDesc(
                "user1", "conv1", "msg1", FeedbackType.ANSWER))
                .thenReturn(Optional.empty());

        feedbackService.sendFeedback("user1", feedback);

        ArgumentCaptor<MessageFeedbackEntity> captor = ArgumentCaptor.forClass(MessageFeedbackEntity.class);
        verify(messageFeedbackRepository).save(captor.capture());
        assertEquals(1, captor.getValue().getScore());
        assertEquals("Great", captor.getValue().getComment());
        assertEquals("user1", captor.getValue().getUserUuid());
        assertEquals(FeedbackStatus.NEW, captor.getValue().getStatus());
    }

    @Test
    @DisplayName("sendFeedback updates existing message feedback and notifies moderators when negative")
    void sendFeedback_updatesExisting() {
        Feedback feedback = new Feedback("conv1", "msg1", false, "Bad", null, null, FeedbackCategory.WRONG_ANSWER, null, null, null);
        MessageFeedbackEntity existing = new MessageFeedbackEntity();
        existing.setScore(1);
        when(messageFeedbackRepository.findFirstByUserUuidAndConversationUuidAndMessageUuidAndFeedbackTypeAndSegmentIsNullOrderByIdDesc(
                "user1", "conv1", "msg1", FeedbackType.ANSWER))
                .thenReturn(Optional.of(existing));

        feedbackService.sendFeedback("user1", feedback);

        verify(messageFeedbackRepository).save(existing);
        assertEquals(-1, existing.getScore());
        assertEquals("Bad", existing.getComment());
        assertEquals(FeedbackCategory.WRONG_ANSWER, existing.getCategory());
        assertEquals(FeedbackStatus.NEW, existing.getStatus());
        verify(notificationService).notifyNegativeFeedback(existing);
    }

    @Test
    @DisplayName("sendFeedback for source creates new when none exists")
    void sendSourceFeedback_createsNew() {
        SourceFeedback feedback = new SourceFeedback("conv1", "msg1", "doc1", true, "Good source", "Q", "A", null);
        when(sourceFeedbackRepository.findByUserUuidAndConversationUuidAndMessageUuidAndDocumentId("user1", "conv1", "msg1", "doc1"))
                .thenReturn(Optional.empty());

        feedbackService.sendFeedback("user1", feedback);

        verify(sourceFeedbackRepository).save(any(SourceFeedbackEntity.class));
    }

    @Test
    @DisplayName("sendFeedback for source notifies moderators when negative")
    void sendSourceFeedback_negative_notifies() {
        SourceFeedback feedback = new SourceFeedback("conv1", "msg1", "doc1", false, "Wrong source", "Q", "A", FeedbackCategory.WRONG_SOURCE);
        when(sourceFeedbackRepository.findByUserUuidAndConversationUuidAndMessageUuidAndDocumentId("user1", "conv1", "msg1", "doc1"))
                .thenReturn(Optional.empty());

        feedbackService.sendFeedback("user1", feedback);

        ArgumentCaptor<SourceFeedbackEntity> captor = ArgumentCaptor.forClass(SourceFeedbackEntity.class);
        verify(sourceFeedbackRepository).save(captor.capture());
        verify(notificationService).notifyNegativeFeedback(captor.getValue());
    }

    @Test
    @DisplayName("getFeedbacks returns mapped list")
    void getFeedbacks_returnsMappedList() {
        SourceFeedbackEntity entity = new SourceFeedbackEntity();
        entity.setConversationUuid("conv1");
        entity.setMessageUuid("msg1");
        entity.setDocumentId("doc1");
        entity.setFeedbackType(SourceFeedbackEntity.FeedbackType.POSITIVE);
        entity.setComment("Nice");
        entity.setQuestion("Q");
        entity.setAnswer("A");

        when(sourceFeedbackRepository.findByUserUuidAndConversationUuidAndMessageUuid("user1", "conv1", "msg1"))
                .thenReturn(List.of(entity));

        List<SourceFeedback> result = feedbackService.getFeedbacks("user1", "conv1", "msg1");

        assertEquals(1, result.size());
        assertTrue(result.get(0).isPositive());
        assertEquals("doc1", result.get(0).documentId());
    }

    @Test
    @DisplayName("an answer passage is a new row, even when a whole-answer feedback exists")
    void sendFeedback_withSegment_insertsWithoutLookingUpTheWholeFeedback() {
        Feedback feedback = new Feedback("conv1", "msg1", false, "faux", "Q?", "A.", FeedbackCategory.WRONG_ANSWER,
                "dès 2025", 4, "Versée dès 2025.");

        feedbackService.sendFeedback("user1", feedback);

        ArgumentCaptor<MessageFeedbackEntity> captor = ArgumentCaptor.forClass(MessageFeedbackEntity.class);
        verify(messageFeedbackRepository).save(captor.capture());
        verify(messageFeedbackRepository, never())
                .findFirstByUserUuidAndConversationUuidAndMessageUuidAndFeedbackTypeAndSegmentIsNullOrderByIdDesc(any(), any(), any(), any());
        assertEquals("dès 2025", captor.getValue().getSegment());
        assertEquals(4, captor.getValue().getSegmentOffset());
        assertEquals("Versée dès 2025.", captor.getValue().getSentence());
        assertEquals(FeedbackType.ANSWER, captor.getValue().getFeedbackType());
    }

    @Test
    @DisplayName("a translation error copies the source text and metadata of the translation at the given index, and notifies")
    void sendTranslationFeedback_error_copiesTheIndexedTranslation() {
        givenTranslations(
                Map.of("sourceText", "Guten Tag", "translatedText", "Bonjour"),
                Map.of("sourceText", "Die Hilflosenentschädigung", "translatedText", "L’indemnité d’impuissance",
                        "metadata", Map.of("model", "m1", "promptName", "p", "promptVersion", "3",
                                "sourceLanguage", "Allemand", "targetLanguage", "fr")));
        var feedback = new TranslationFeedback("conv1", "msg1", 1, false, "impuissance", 14, "L’indemnité d’impuissance",
                TranslationErrorType.TERMINOLOGY, "impotent", null);

        feedbackService.sendFeedback("user1", feedback);

        ArgumentCaptor<MessageFeedbackEntity> captor = ArgumentCaptor.forClass(MessageFeedbackEntity.class);
        verify(messageFeedbackRepository).save(captor.capture());
        MessageFeedbackEntity saved = captor.getValue();
        assertEquals(FeedbackType.TRANSLATION, saved.getFeedbackType());
        assertEquals(-1, saved.getScore());
        assertEquals("Die Hilflosenentschädigung", saved.getQuestion());
        assertEquals("L’indemnité d’impuissance", saved.getAnswer());
        assertEquals(TranslationErrorType.TERMINOLOGY, saved.getErrorType());
        assertEquals("impotent", saved.getCorrection());
        assertEquals("m1", saved.getModel());
        assertEquals("3", saved.getPromptVersion());
        assertEquals("Allemand", saved.getSourceLanguage());
        assertEquals("user1", saved.getUserUuid());
        assertEquals(1, saved.getTranslationIndex());
        verify(notificationService).notifyNegativeFeedback(saved);
    }

    @Test
    @DisplayName("a passage shared by two translations is attached to the one at the given index")
    void sendTranslationFeedback_commonPassage_usesTheIndex() {
        givenTranslations(
                Map.of("sourceText", "Stand 2026", "translatedText", "État 2026", "metadata", Map.of("targetLanguage", "fr")),
                Map.of("sourceText", "Stato 2026", "translatedText", "Stand 2026", "metadata", Map.of("targetLanguage", "de")));
        var feedback = new TranslationFeedback("conv1", "msg1", 1, false, "2026", 6, "Stand 2026",
                TranslationErrorType.NUMBERS_NAMES, "2025", null);

        feedbackService.sendFeedback("user1", feedback);

        ArgumentCaptor<MessageFeedbackEntity> captor = ArgumentCaptor.forClass(MessageFeedbackEntity.class);
        verify(messageFeedbackRepository).save(captor.capture());
        assertEquals("Stato 2026", captor.getValue().getQuestion());
        assertEquals("de", captor.getValue().getTargetLanguage());
        assertEquals(1, captor.getValue().getTranslationIndex());
    }

    @Test
    @DisplayName("an index out of range, or no index with several translations, is not found")
    void sendTranslationFeedback_invalidIndex_throws() {
        givenTranslations(Map.of("translatedText", "Bonjour"), Map.of("translatedText", "Salut"));

        assertThrows(TranslationNotFoundException.class, () -> feedbackService.sendFeedback("user1",
                new TranslationFeedback("conv1", "msg1", 2, true, null, null, null, null, null, null)));
        assertThrows(TranslationNotFoundException.class, () -> feedbackService.sendFeedback("user1",
                new TranslationFeedback("conv1", "msg1", null, true, null, null, null, null, null, null)));
        verify(messageFeedbackRepository, never()).save(any());
    }

    @Test
    @DisplayName("a translation 👍 without segment overwrites the previous one of the same translation")
    void sendTranslationFeedback_wholeThumbsUp_overwrites() {
        givenTranslations(Map.of("sourceText", "Guten Tag", "translatedText", "Bonjour"));
        MessageFeedbackEntity existing = new MessageFeedbackEntity();
        existing.setFeedbackType(FeedbackType.TRANSLATION);
        when(messageFeedbackRepository.findFirstByUserUuidAndConversationUuidAndMessageUuidAndFeedbackTypeAndTranslationIndexAndSegmentIsNullOrderByIdDesc(
                "user1", "conv1", "msg1", FeedbackType.TRANSLATION, 0)).thenReturn(Optional.of(existing));

        feedbackService.sendFeedback("user1", new TranslationFeedback("conv1", "msg1", null, true, null, null, null, null, null, "top"));

        verify(messageFeedbackRepository).save(existing);
        assertEquals(1, existing.getScore());
        assertEquals("top", existing.getComment());
        assertEquals("Guten Tag", existing.getQuestion());
        assertNull(existing.getModel());
        verifyNoInteractions(notificationService);
    }

    @Test
    @DisplayName("a message of another user, or without translation, is not found")
    void sendTranslationFeedback_noTranslation_throws() {
        MessageEntity otherUser = new MessageEntity();
        otherUser.setUserId("user2");
        otherUser.setTranslationMeta(List.of(Map.of("translatedText", "Bonjour")));
        when(conversationRepository.findByConversationIdAndMessageId("conv1", "msg1")).thenReturn(Optional.of(otherUser));
        var feedback = new TranslationFeedback("conv1", "msg1", null, true, null, null, null, null, null, null);

        assertThrows(TranslationNotFoundException.class, () -> feedbackService.sendFeedback("user1", feedback));

        otherUser.setUserId("user1");
        otherUser.setTranslationMeta(null);
        assertThrows(TranslationNotFoundException.class, () -> feedbackService.sendFeedback("user1", feedback));
        verify(messageFeedbackRepository, never()).save(any());
    }

    @SafeVarargs
    private void givenTranslations(Map<String, Object>... translations) {
        MessageEntity message = new MessageEntity();
        message.setUserId("user1");
        message.setTranslationMeta(List.of(translations));
        when(conversationRepository.findByConversationIdAndMessageId("conv1", "msg1")).thenReturn(Optional.of(message));
    }
}
