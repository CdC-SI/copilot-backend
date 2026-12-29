package zas.admin.zec.backend.actions.converse;

import zas.admin.zec.backend.actions.artifact.ArtifactService;
import zas.admin.zec.backend.actions.task.TaskService;
import zas.admin.zec.backend.config.properties.ToolApprovalProperties;
import zas.admin.zec.backend.tools.ToolApprovalService;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.ValueSource;
import org.mockito.ArgumentCaptor;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.prompt.ChatOptions;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Sinks;
import reactor.util.context.Context;
import zas.admin.zec.backend.prompts.PromptRegistry;
import zas.admin.zec.backend.config.ChatClientConfig;
import zas.admin.zec.backend.actions.summarize.LlmOcrService;
import zas.admin.zec.backend.actions.workspace.WorkspaceService;
import zas.admin.zec.backend.config.properties.AttachmentOcrProperties;
import zas.admin.zec.backend.persistence.entity.ConversationTitleEntity;
import zas.admin.zec.backend.persistence.entity.MessageEntity;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;
import zas.admin.zec.backend.persistence.repository.ConversationDossierRepository;
import zas.admin.zec.backend.persistence.repository.ConversationRepository;
import zas.admin.zec.backend.persistence.repository.ConversationTitleRepository;
import zas.admin.zec.backend.rag.ChatStatus;
import zas.admin.zec.backend.rag.TurnStatus;
import zas.admin.zec.backend.rag.TurnTrace;
import zas.admin.zec.backend.rag.TurnUsage;
import zas.admin.zec.backend.rag.UsedDocuments;
import zas.admin.zec.backend.rag.token.ApprovalRequiredToken;
import zas.admin.zec.backend.rag.token.CitationToken;
import zas.admin.zec.backend.rag.token.SourceToken;
import zas.admin.zec.backend.rag.token.StatusToken;
import zas.admin.zec.backend.rag.token.SuggestionToken;
import zas.admin.zec.backend.rag.token.TextToken;
import zas.admin.zec.backend.rag.token.TranslationToken;
import zas.admin.zec.backend.rag.token.Token;
import zas.admin.zec.backend.rag.token.ToolCallToken;
import zas.admin.zec.backend.rag.token.ToolResultToken;
import zas.admin.zec.backend.rag.token.TurnTraceToken;
import zas.admin.zec.backend.rag.token.WorkspaceToken;
import zas.admin.zec.backend.observability.TurnUsageEvent;
import zas.admin.zec.backend.tools.ToolCallRecorder;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.dao.DataAccessResourceFailureException;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDateTime;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

/**
 * F3/F3b : enregistrement de la réponse interrompue (Stop, déconnexion), remplacement du dernier échange
 * (régénération / édition) et sérialisation des générations dans {@link ConversationService#streamAnswer}.
 */
@ExtendWith(MockitoExtension.class)
class ConversationServiceStreamTest {

    private static final String USER = "user";
    private static final String CONVERSATION = "conv";
    private static final Duration ASYNC = Duration.ofSeconds(5);

    @Mock
    private ConversationRepository conversationRepository;
    @Mock
    private ConversationTitleRepository titleRepository;
    @Mock
    private ChatServiceFactory chatServiceFactory;
    // Lenient : le service appelle d'abord la surcharge avec recorder (non stubbée, renvoie null) puis la surcharge stubbée.
    @Mock(strictness = Mock.Strictness.LENIENT)
    private ChatService chatService;
    @Mock
    private ChatModel chatModel;

    private final GenerationRegistry registry = new GenerationRegistry();
    private final ConversationMemory memory = mock(ConversationMemory.class);
    private final ApplicationEventPublisher eventPublisher = mock(ApplicationEventPublisher.class);
    private final ToolApprovalService approvals =
            new ToolApprovalService(new ToolApprovalProperties(List.of(), Duration.ofSeconds(5)));
    private ConversationService service;
    private final List<ChatStreamEvent> emitted = new CopyOnWriteArrayList<>();

    @BeforeEach
    void setUp() {
        lenient().when(chatModel.getOptions()).thenReturn(ChatOptions.builder().build());
        lenient().when(chatServiceFactory.resolve(any())).thenReturn(chatService);
        service = new ConversationService(conversationRepository, titleRepository,
                mock(AttachmentRepository.class), chatServiceFactory, ChatClientConfig.builder(chatModel, ObservationRegistry.NOOP), mock(LlmOcrService.class),
                mock(WorkspaceService.class), eventPublisher,
                new TransactionTemplate(mock(PlatformTransactionManager.class)),
                new AttachmentOcrProperties(AttachmentOcrProperties.Engine.PIPELINE, 1000,
                        Duration.ofSeconds(5), Duration.ofHours(1)), registry, approvals, new PromptRegistry(), memory,
                mock(ConversationDossierRepository.class), mock(TaskService.class), mock(ArtifactService.class));
    }

    @Test
    @DisplayName("fin normale : start, contenu, puis done émis après l'enregistrement de la question et de la réponse")
    void normalCompletion_savesFullAnswer() {
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.just(text("Bon"), text("jour")));
        when(conversationRepository.save(any(MessageEntity.class))).thenAnswer(invocation -> {
            // done ne doit pas encore avoir été émis au moment de l'enregistrement.
            assertTrue(emitted.stream().noneMatch(e -> e.type().equals(ChatStreamEvent.DONE)));
            return invocation.getArgument(0);
        });

        var output = stream(question(null)).doOnNext(emitted::add).collectList().block(ASYNC);

        assertEquals(List.of("start", "text_delta", "text_delta", "done"), types(output));
        var start = (ChatStreamEvent.Start) output.get(0).data();
        assertEquals(CONVERSATION, start.conversationId());
        assertEquals(new ChatStreamEvent.TextDelta("Bon"), output.get(1).data());
        assertEquals(new ChatStreamEvent.Done(start.messageId(), false), output.get(3).data());
        var saved = savedMessages(2);
        assertEquals("user", saved.get(0).getRole());
        assertEquals("Question ?", saved.get(0).getMessage());
        assertFalse(saved.get(0).isInterrupted());
        assertEquals("assistant", saved.get(1).getRole());
        assertEquals(start.messageId(), saved.get(1).getMessageId());
        assertEquals("Bonjour", saved.get(1).getMessage());
        assertFalse(saved.get(1).isInterrupted());
        verify(conversationRepository, never()).deleteByUserIdAndConversationIdAndMessageIdIn(any(), any(), any());
    }

    @Test
    @DisplayName("statut, source, suggestion et workspace : événements typés, sources et suggestions dédoublonnées")
    void tokens_areMappedToTypedEvents() {
        var source = SourceToken.fromFileWithDetails("doc-1", "Mémento.pdf", "2", "", "in_force");
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.just(
                new StatusToken(ChatStatus.RETRIEVAL, "fr"), new WorkspaceToken("AVS"), source, source,
                new SuggestionToken("Et ensuite ?"), new SuggestionToken("Et ensuite ?"), text("Réponse")));

        var output = stream(question(null)).collectList().block(ASYNC);

        assertEquals(List.of("start", "status", "workspace", "source", "suggestion", "text_delta", "done"), types(output));
        assertEquals(new ChatStreamEvent.Status("retrieval", "Recherche des documents pertinents"), output.get(1).data());
        assertEquals(new ChatStreamEvent.Workspace("AVS"), output.get(2).data());
        assertEquals(Source.fromToken(source), output.get(3).data());
        assertEquals(new ChatStreamEvent.Suggestion("Et ensuite ?"), output.get(4).data());
    }

    @Test
    @DisplayName("nouvelle conversation : titre provisoire avant done, titre généré après done, puis fin du flux")
    void newConversation_generatesTitleAfterDone() throws Exception {
        Sinks.Many<Token> llm = Sinks.many().unicast().onBackpressureBuffer();
        when(chatService.answer(any(), eq(USER), any())).thenReturn(llm.asFlux());
        when(titleRepository.insertIfAbsent(eq(USER), eq(CONVERSATION), eq("Question ?"), any(), any())).thenReturn(1);
        when(chatModel.call(any(Prompt.class))).thenAnswer(invocation -> {
            assertEquals(ChatStreamEvent.DONE, emitted.getLast().type());
            return new ChatResponse(List.of(new Generation(new AssistantMessage("Titre"))));
        });
        var title = new ConversationTitleEntity();
        when(titleRepository.findByUserIdAndConversationId(USER, CONVERSATION)).thenReturn(Optional.of(title));

        // Collecteur abonné avant la fin de la réponse : il reçoit done avant la génération du titre.
        var collected = stream(question(null)).doOnNext(emitted::add).collectList().toFuture();
        llm.tryEmitNext(text("Réponse"));
        llm.tryEmitComplete();
        var output = collected.get(ASYNC.toMillis(), TimeUnit.MILLISECONDS);

        assertEquals(ChatStreamEvent.DONE, output.getLast().type());
        assertEquals("Titre", title.getTitle());
    }

    @Test
    @DisplayName("T6 : suppression de la conversation : génération arrêtée et échange enregistré avant la suppression")
    void delete_stopsAndAwaitsTheGeneration() {
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.never());
        var pending = approvals.open(USER, CONVERSATION);
        stream(question(null)).subscribe(emitted::add);
        verify(chatService, timeout(ASYNC.toMillis())).answer(any(), any(), any());

        service.delete(USER, CONVERSATION);

        var inOrder = inOrder(conversationRepository);
        inOrder.verify(conversationRepository, times(2)).save(any(MessageEntity.class));
        inOrder.verify(conversationRepository).deleteByUserIdAndConversationId(USER, CONVERSATION);
        assertEquals(ToolApprovalService.Decision.CANCELLED, approvals.await(pending.approvalId()));
        assertDoesNotThrow(() -> registry.finish(registry.begin("next", USER, on(CONVERSATION))));
    }

    @Test
    @DisplayName("T6 : déconnexion : la génération se poursuit, réponse complète enregistrée non interrompue")
    void disconnect_generationContinuesUntilSaved() {
        Sinks.Many<Token> llm = Sinks.many().unicast().onBackpressureBuffer();
        var llmCancelled = new AtomicBoolean();
        when(chatService.answer(any(), eq(USER), any())).thenReturn(llm.asFlux().doOnCancel(() -> llmCancelled.set(true)));
        llm.tryEmitNext(text("Réponse "));

        // take(2) annule l'abonnement après start et le premier token, comme une déconnexion du client.
        assertEquals(List.of("start", "text_delta"), types(stream(question(null)).take(2).collectList().block(ASYNC)));
        llm.tryEmitNext(text("complète"));
        llm.tryEmitComplete();

        var saved = savedMessages(2);
        assertEquals("Réponse complète", saved.get(1).getMessage());
        assertFalse(saved.get(1).isInterrupted());
        assertFalse(llmCancelled.get(), "la déconnexion ne doit pas annuler l'appel LLM");
    }

    @Test
    @DisplayName("T6 : reprise après le dernier événement reçu, par le propriétaire uniquement, tant que la génération est en cours")
    void resume_replaysEventsAfterLastEventId() {
        Sinks.Many<Token> llm = Sinks.many().unicast().onBackpressureBuffer();
        when(chatService.answer(any(), eq(USER), any())).thenReturn(llm.asFlux());
        llm.tryEmitNext(text("Bon"));

        var first = service.streamAnswer(question(null), USER, Context.empty()).take(2).collectList().block(ASYNC);
        var messageId = ((ChatStreamEvent.Start) first.getFirst().event().data()).messageId();
        assertEquals(List.of(0L, 1L), first.stream().map(GenerationRegistry.Event::id).toList());
        assertTrue(service.resumeAnswer("other", CONVERSATION, messageId, 1).isEmpty());
        assertTrue(service.resumeAnswer(USER, "other", messageId, 1).isEmpty());
        assertEquals(new ActiveGeneration(messageId, "Question ?", null),
                service.getByConversationIdAndUserId(CONVERSATION, USER).generation());

        var resumed = service.resumeAnswer(USER, CONVERSATION, messageId, 1).orElseThrow();
        llm.tryEmitNext(text("jour"));
        llm.tryEmitComplete();

        var output = resumed.collectList().block(ASYNC);
        assertEquals(List.of(2L, 3L), output.stream().map(GenerationRegistry.Event::id).toList());
        assertEquals(new ChatStreamEvent.TextDelta("jour"), output.getFirst().event().data());
        assertEquals(new ChatStreamEvent.Done(messageId, false), output.getLast().event().data());
        assertTrue(service.resumeAnswer(USER, CONVERSATION, messageId, 1).isEmpty(), "génération terminée");
        assertNull(service.getByConversationIdAndUserId(CONVERSATION, USER).generation());
    }

    @Test
    @DisplayName("T6 : le contexte Reactor de la requête est transmis à la génération")
    void context_isPropagatedToTheGeneration() {
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.deferContextual(context ->
                Flux.just(text(context.get("key")))));

        var output = service.streamAnswer(question(null), USER, Context.of("key", "value"))
                .map(GenerationRegistry.Event::event).collectList().block(ASYNC);

        assertEquals(new ChatStreamEvent.TextDelta("value"), output.get(1).data());
    }

    @Test
    @DisplayName("régénération : dernier échange exclu du contexte puis supprimé dans la transaction d'enregistrement")
    void regenerate_excludesAndDeletesLastExchange() {
        when(conversationRepository.findByConversationIdAndUserIdOrderByTimestamp(eq(CONVERSATION), eq(USER), any()))
                .thenReturn(history());
        var context = new AtomicReference<List<Message>>();
        when(chatService.answer(any(), eq(USER), any())).thenAnswer(invocation -> {
            context.set(invocation.getArgument(2));
            return Flux.just(text("Nouvelle réponse"));
        });

        stream(question("a2")).collectList().block(ASYNC);

        assertEquals(List.of("u1", "a1"), context.get().stream().map(Message::messageId).toList());
        var inOrder = inOrder(conversationRepository);
        inOrder.verify(conversationRepository).deleteByUserIdAndConversationIdAndMessageIdIn(USER, CONVERSATION, List.of("u2", "a2"));
        inOrder.verify(conversationRepository, times(2)).save(any(MessageEntity.class));
        var saved = savedMessages(2);
        assertEquals("Nouvelle réponse", saved.get(1).getMessage());
        assertFalse(saved.get(1).isInterrupted());
    }

    @Test
    @DisplayName("erreur : rien n'est enregistré et l'échange à remplacer est conservé")
    void error_keepsPreviousExchange() {
        when(conversationRepository.findByConversationIdAndUserIdOrderByTimestamp(eq(CONVERSATION), eq(USER), any()))
                .thenReturn(history());
        when(chatService.answer(any(), eq(USER), any()))
                .thenReturn(Flux.concat(Flux.just(text("Début")), Flux.error(new IllegalStateException("boom"))));

        var output = stream(question("a2")).collectList().block(ASYNC);

        assertEquals(List.of("start", "text_delta", "error"), types(output));
        assertEquals(new ChatStreamEvent.Error(ChatStreamEvent.GENERATION_FAILED, "boom"), output.get(2).data());
        verify(conversationRepository, never()).deleteByUserIdAndConversationIdAndMessageIdIn(any(), any(), any());
        verify(conversationRepository, never()).save(any(MessageEntity.class));
    }

    @ParameterizedTest(name = "{0}")
    @ValueSource(strings = {"a1", "u2", "inconnu"})
    @DisplayName("régénération d'un message qui n'est pas la dernière réponse : 409 avant tout streaming, registre libéré")
    void regenerate_notLastAnswer_isRejected(String replaceMessageId) {
        when(conversationRepository.findByConversationIdAndUserIdOrderByTimestamp(eq(CONVERSATION), eq(USER), any()))
                .thenReturn(history());

        var conflict = assertThrows(ConversationConflictException.class,
                () -> stream(question(replaceMessageId)));

        assertEquals(ConversationConflictException.TURN_NOT_REPLACEABLE, conflict.getCode());
        verifyNoInteractions(chatService);
        assertDoesNotThrow(() -> registry.finish(registry.begin("next", USER, on(CONVERSATION))));
    }

    @Test
    @DisplayName("régénération sans échange précédent : 409")
    void regenerate_withoutPreviousExchange_isRejected() {
        var conflict = assertThrows(ConversationConflictException.class,
                () -> stream(question("a2")));

        assertEquals(ConversationConflictException.TURN_NOT_REPLACEABLE, conflict.getCode());
    }

    @Test
    @DisplayName("Stop : production arrêtée, réponse partielle enregistrée puis done {interrupted: true}, registre libéré")
    void stop_savesPartialAnswerThenEmitsInterruptedDone() {
        var llmCancelled = new CountDownLatch(1);
        when(chatService.answer(any(), eq(USER), any())).thenReturn(
                Flux.concat(Flux.just(text("Réponse "), text("partielle")), Flux.<Token>never())
                        .doOnCancel(llmCancelled::countDown));
        when(conversationRepository.save(any(MessageEntity.class))).thenAnswer(invocation -> {
            assertTrue(emitted.stream().noneMatch(e -> e.type().equals(ChatStreamEvent.DONE)));
            return invocation.getArgument(0);
        });

        var output = stream(question(null))
                .doOnNext(emitted::add)
                .doOnNext(event -> {
                    if (emitted.size() == 3) {
                        var start = (ChatStreamEvent.Start) emitted.getFirst().data();
                        assertTrue(service.stopGeneration(USER, CONVERSATION, start.messageId()));
                    }
                })
                .collectList().block(ASYNC);

        assertEquals(List.of("start", "text_delta", "text_delta", "done"), types(output));
        var start = (ChatStreamEvent.Start) output.getFirst().data();
        assertEquals(new ChatStreamEvent.Done(start.messageId(), true), output.getLast().data());
        assertEquals(0, llmCancelled.getCount(), "le Stop doit annuler l'appel LLM");
        var saved = savedMessages(2);
        assertEquals("Réponse partielle", saved.get(1).getMessage());
        assertTrue(saved.get(1).isInterrupted());
        assertFalse(service.stopGeneration(USER, CONVERSATION, start.messageId()), "génération terminée");
        assertDoesNotThrow(() -> registry.finish(registry.begin("next", USER, on(CONVERSATION))));
    }

    @Test
    @DisplayName("T1 : appels de tools et demande d'approbation transmis en événements typés")
    void toolTokens_areMappedToTypedEvents() {
        var expiresAt = Instant.parse("2026-01-01T10:00:00Z");
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.just(
                new ToolCallToken("1", "get_attachment_content", Map.of("attachmentId", 3)),
                new ApprovalRequiredToken("1", "appr-1", "get_attachment_content", Map.of("attachmentId", 3), expiresAt,
                        true, false),
                new ToolResultToken("1", "get_attachment_content", "rejected", 0, 0),
                text("Réponse")));

        var output = stream(question(null)).collectList().block(ASYNC);

        assertEquals(List.of("start", "tool_call", "approval_required", "tool_result", "text_delta", "done"), types(output));
        assertEquals(new ChatStreamEvent.ToolCall("1", "get_attachment_content", Map.of("attachmentId", 3)),
                output.get(1).data());
        assertEquals(new ChatStreamEvent.ApprovalRequired("1", "appr-1", "get_attachment_content",
                Map.of("attachmentId", 3), "2026-01-01T10:00:00Z", true, false), output.get(2).data());
        assertEquals(new ChatStreamEvent.ToolResult("1", "get_attachment_content", "rejected", 0, 0),
                output.get(3).data());
        assertEquals("""
                {"id":"1","approvalId":"appr-1","name":"get_attachment_content","arguments":{"attachmentId":3},\
                "expiresAt":"2026-01-01T10:00:00Z","conversationGrantAllowed":true,"editable":false}""",
                ConversationController.toServerSentEvent(new GenerationRegistry.Event(2, output.get(2))).data());
    }

    @Test
    @DisplayName("T1 : le Stop annule les approbations en attente de la conversation")
    void stop_cancelsPendingApprovals() {
        // Le Stop peut intervenir avant même l'appel au ChatService.
        lenient().when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.never());
        var otherConversation = approvals.open(USER, "other");
        var pending = approvals.open(USER, CONVERSATION);

        var subscription = stream(question(null)).doOnNext(emitted::add).subscribe();
        try {
            var messageId = ((ChatStreamEvent.Start) emitted.getFirst().data()).messageId();
            assertTrue(service.stopGeneration(USER, CONVERSATION, messageId));

            assertEquals(ToolApprovalService.Decision.CANCELLED, approvals.await(pending.approvalId()));
            assertEquals(ToolApprovalService.DecisionOutcome.RECORDED, service.decideToolApproval(USER, "other",
                    otherConversation.approvalId(), ToolApprovalService.Verdict.APPROVE, null));
        } finally {
            subscription.dispose();
        }
    }

    @Test
    @DisplayName("Stop : refusé pour un autre utilisateur, une autre conversation ou une génération inconnue")
    void stop_otherOwnerOrUnknown_isRejected() {
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.never());

        var subscription = stream(question(null)).doOnNext(emitted::add).subscribe();
        try {
            var messageId = ((ChatStreamEvent.Start) emitted.getFirst().data()).messageId();
            assertFalse(service.stopGeneration("other", CONVERSATION, messageId));
            assertFalse(service.stopGeneration(USER, "other", messageId));
            assertFalse(service.stopGeneration(USER, CONVERSATION, "inconnu"));
        } finally {
            subscription.dispose();
        }
    }

    @Test
    @DisplayName("nouvelle question pendant qu'une réponse est produite : 409 GENERATION_IN_PROGRESS")
    void secondGeneration_whileStreaming_isRejected() {
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.never());

        var subscription = stream(question(null)).subscribe();
        try {
            var conflict = assertThrows(ConversationConflictException.class,
                    () -> stream(question(null)));
            assertEquals(ConversationConflictException.GENERATION_IN_PROGRESS, conflict.getCode());
        } finally {
            subscription.dispose();
        }
    }

    @Test
    @DisplayName("régénération pendant l'enregistrement de la réponse interrompue : attend le commit avant de relire l'historique")
    void regenerate_whileSaving_waitsForCommit() throws Exception {
        var release = new CountDownLatch(1);
        var saved = new CopyOnWriteArrayList<MessageEntity>();
        when(conversationRepository.save(any(MessageEntity.class))).thenAnswer(invocation -> {
            assertTrue(release.await(ASYNC.toMillis(), TimeUnit.MILLISECONDS));
            saved.add(invocation.getArgument(0));
            return invocation.getArgument(0);
        });
        when(conversationRepository.findByConversationIdAndUserIdOrderByTimestamp(eq(CONVERSATION), eq(USER), any()))
                .thenAnswer(invocation -> List.copyOf(saved));
        when(chatService.answer(any(), eq(USER), any()))
                .thenReturn(Flux.concat(Flux.just(text("Début")), Flux.<Token>never()))
                .thenReturn(Flux.just(text("Nouvelle réponse")));

        // Stop après le premier token : l'enregistrement (bloqué) démarre.
        var first = stream(question(null)).take(2).collectList().block(ASYNC);
        var interruptedId = ((ChatStreamEvent.Start) first.getFirst().data()).messageId();
        assertTrue(service.stopGeneration(USER, CONVERSATION, interruptedId));
        verify(conversationRepository, timeout(ASYNC.toMillis())).save(any(MessageEntity.class));

        var regenerate = CompletableFuture.supplyAsync(() -> stream(question(interruptedId)));
        Thread.sleep(200);
        assertFalse(regenerate.isDone(), "la régénération doit attendre la fin de l'enregistrement");

        release.countDown();
        var output = regenerate.get(ASYNC.toMillis(), TimeUnit.MILLISECONDS).collectList().block(ASYNC);

        assertEquals(ChatStreamEvent.DONE, output.getLast().type());
        verify(conversationRepository).deleteByUserIdAndConversationIdAndMessageIdIn(eq(USER), eq(CONVERSATION),
                argThat(ids -> ids.contains(interruptedId) && ids.size() == 2));
    }

    @Test
    @DisplayName("traduction : événement translation, enregistrée avec la réponse et rendue dans l'historique")
    void translation_isStreamedSavedAndReloaded() {
        var token = new TranslationToken("Hallo", "Bonjour", Map.of("targetLanguage", "fr"));
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.just(token, text("Bonjour")));

        var output = stream(question(null)).collectList().block(ASYNC);

        assertEquals(List.of("start", "translation", "text_delta", "done"), types(output));
        assertEquals(new ChatStreamEvent.Translation("Hallo", "Bonjour", Map.of("targetLanguage", "fr")),
                output.get(1).data());
        var saved = savedMessages(2);
        assertNull(saved.get(0).getTranslationMeta(), "rien sur la question");
        assertEquals(List.of(token.toMap()), saved.get(1).getTranslationMeta());

        when(conversationRepository.findByConversationIdAndUserIdOrderByTimestamp(eq(CONVERSATION), eq(USER), any()))
                .thenReturn(List.of(saved.get(1)));
        assertEquals(List.of(token.toMap()),
                service.getByConversationIdAndUserId(CONVERSATION, USER).messages().getFirst().translations());
    }

    @Test
    @DisplayName("historique : le flag interrupted est exposé sur les messages de la conversation")
    void history_exposesInterruptedFlag() {
        var interrupted = entity("a1", "assistant", 2);
        interrupted.setInterrupted(true);
        when(conversationRepository.findByConversationIdAndUserIdOrderByTimestamp(eq(CONVERSATION), eq(USER), any()))
                .thenReturn(List.of(entity("u1", "user", 1), interrupted));

        var messages = service.getByConversationIdAndUserId(CONVERSATION, USER).messages();

        assertFalse(messages.get(0).interrupted());
        assertTrue(messages.get(1).interrupted());
    }

    @Test
    @DisplayName("F2a : citation émise ; trace, usage et versions de prompts enregistrés ; usage publié ; compaction déclenchée")
    void citationTraceAndUsage_arePersisted() {
        var usage = new TurnUsage(List.of(new TurnUsage.LlmCall("agent", 100, 20, null)), List.of());
        var trace = new TurnTrace(TurnStatus.ANSWER, List.of(), UsedDocuments.none(), List.of(), usage,
                Map.of("agentic-system/fr", "v1"));
        var cited = SourceToken.fromFileWithDetails("doc-1", "Mémento.pdf", "2", "", "in_force").withCitation(1);
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.just(
                new TurnTraceToken(TurnTrace.empty().withPrompts(Map.of("agentic-system/fr", "v1"))),
                new CitationToken(1, cited), new CitationToken(1, cited), text("Délai [^1]."),
                new TurnTraceToken(trace)));

        var output = stream(question(null)).collectList().block(ASYNC);

        assertEquals(List.of("start", "citation", "citation", "text_delta", "done"), types(output));
        var saved = savedMessages(2).get(1);
        assertEquals("Délai [^1].", saved.getMessage());
        assertEquals(1, saved.getSources().length, "source citée enregistrée une seule fois");
        var source = ConversationService.fromSourceString(saved.getSources()[0]);
        assertEquals("doc-1", source.documentId());
        assertEquals(1, source.citation());
        assertEquals("answer", saved.getConsultedSources().get("turn_status"));
        assertEquals(Map.of("agentic-system/fr", "v1"), saved.getConsultedSources().get("prompts"));
        assertEquals(1, saved.getUsage().get("llm_calls"));
        assertEquals(List.of(), saved.getToolCalls());
        verify(eventPublisher, timeout(ASYNC.toMillis())).publishEvent(new TurnUsageEvent(usage, null));
        verify(memory, timeout(ASYNC.toMillis())).compactAsync(eq(USER), eq(CONVERSATION), eq("fr"), any());
    }

    @Test
    @DisplayName("sans trace de fin de tour : appels de tools du recorder enregistrés quand même")
    void withoutTurnTrace_recordedToolCallsAreSaved() {
        when(chatService.answer(any(), eq(USER), any(), any())).thenAnswer(invocation -> {
            AtomicReference<ToolCallRecorder> recorderReference = invocation.getArgument(3);
            var recorder = new ToolCallRecorder(new CopyOnWriteArrayList<>());
            recorder.wrap(tool("search_social_insurance_documentation"))[0].call("{\"query\":\"rente\"}");
            recorderReference.set(recorder);
            return Flux.just(text("Réponse"));
        });

        stream(question(null)).collectList().block(ASYNC);

        var saved = savedMessages(2).get(1);
        assertEquals("unknown", saved.getConsultedSources().get("turn_status"));
        assertEquals(1, saved.getToolCalls().size());
        assertEquals("search_social_insurance_documentation", saved.getToolCalls().getFirst().get("tool"));
        assertEquals(Map.of("query", "rente"), saved.getToolCalls().getFirst().get("arguments"));
        assertNull(saved.getUsage());
        verify(eventPublisher, never()).publishEvent(any(TurnUsageEvent.class));
    }

    @Test
    @DisplayName("échec de la mise à jour du titre après done : journalisé, la réponse se termine normalement")
    void titleFailureAfterDone_doesNotAffectTheAnswer() {
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.just(text("Réponse")));
        when(titleRepository.insertIfAbsent(eq(USER), eq(CONVERSATION), eq("Question ?"), any(), any())).thenReturn(1);
        when(chatModel.call(any(Prompt.class)))
                .thenReturn(new ChatResponse(List.of(new Generation(new AssistantMessage("Titre")))));
        when(titleRepository.findByUserIdAndConversationId(USER, CONVERSATION))
                .thenThrow(new IllegalStateException("db down"));

        var output = stream(question(null)).collectList().block(ASYNC);

        assertEquals(List.of("start", "text_delta", "done"), types(output));
    }

    @Test
    @DisplayName("échec de l'enregistrement de l'échange : événement error et génération libérée")
    void saveFailure_emitsErrorAndReleasesTheGeneration() {
        when(chatService.answer(any(), eq(USER), any())).thenReturn(Flux.just(text("Réponse")));
        when(conversationRepository.save(any(MessageEntity.class)))
                .thenThrow(new DataAccessResourceFailureException("db down"));

        var output = stream(question(null)).collectList().block(ASYNC);

        assertEquals(List.of("start", "text_delta", "error"), types(output));
        assertEquals(ChatStreamEvent.GENERATION_FAILED, ((ChatStreamEvent.Error) output.getLast().data()).code());
        assertDoesNotThrow(() -> registry.finish(registry.begin("next", USER, on(CONVERSATION))));
    }

    private Flux<ChatStreamEvent> stream(Question question) {
        return service.streamAnswer(question, USER, Context.empty()).map(GenerationRegistry.Event::event);
    }

    private static Question on(String conversationId) {
        return Question.builder().query("Question ?").conversationId(conversationId).build();
    }

    private static ToolCallback tool(String name) {
        return new ToolCallback() {
            @Override
            public ToolDefinition getToolDefinition() {
                return ToolDefinition.builder().name(name).description(name).inputSchema("{}").build();
            }

            @Override
            public String call(String toolInput) {
                return "<document id=\"d1\">…</document>";
            }
        };
    }

    private static Question question(String replaceMessageId) {
        return Question.builder()
                .query("Question ?")
                .language("fr")
                .conversationId(CONVERSATION)
                .replaceMessageId(replaceMessageId)
                .build()
                .withDefaults();
    }

    private static Token text(String content) {
        return new TextToken(content);
    }

    private static List<String> types(List<ChatStreamEvent> events) {
        return events.stream().map(ChatStreamEvent::type).toList();
    }

    private List<MessageEntity> savedMessages(int expected) {
        var captor = ArgumentCaptor.forClass(MessageEntity.class);
        verify(conversationRepository, timeout(ASYNC.toMillis()).times(expected)).save(captor.capture());
        return new ArrayList<>(captor.getAllValues());
    }

    private static List<MessageEntity> history() {
        return List.of(entity("u1", "user", 1), entity("a1", "assistant", 2),
                entity("u2", "user", 3), entity("a2", "assistant", 4));
    }

    private static MessageEntity entity(String messageId, String role, int minute) {
        var entity = new MessageEntity();
        entity.setMessageId(messageId);
        entity.setUserId(USER);
        entity.setConversationId(CONVERSATION);
        entity.setRole(role);
        entity.setMessage(messageId);
        entity.setLanguage("fr");
        entity.setTimestamp(LocalDateTime.of(2026, 1, 1, 10, minute));
        entity.setSources(new String[0]);
        entity.setSuggestions(new String[0]);
        return entity;
    }
}
