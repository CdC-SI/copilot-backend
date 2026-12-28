package zas.admin.zec.backend.actions.converse;

import zas.admin.zec.backend.config.properties.ToolApprovalProperties;
import zas.admin.zec.backend.tools.ToolApprovalService;
import io.micrometer.observation.ObservationRegistry;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.messages.AssistantMessage;
import org.springframework.ai.chat.messages.MessageType;
import org.springframework.ai.chat.metadata.ChatResponseMetadata;
import org.springframework.ai.chat.metadata.DefaultUsage;
import org.springframework.ai.chat.model.ChatModel;
import org.springframework.ai.chat.model.ChatResponse;
import org.springframework.ai.chat.model.Generation;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.ai.tool.definition.ToolDefinition;
import org.springframework.ai.chat.prompt.Prompt;
import org.springframework.ai.document.Document;
import org.springframework.ai.model.tool.ToolCallingChatOptions;
import reactor.core.publisher.Flux;
import reactor.util.context.Context;
import zas.admin.zec.backend.config.ChatClientConfig;
import zas.admin.zec.backend.config.security.DossierAccess;
import zas.admin.zec.backend.config.security.UserToken;
import zas.admin.zec.backend.rag.TurnCitations;
import zas.admin.zec.backend.rag.token.WorkspaceToken;
import zas.admin.zec.backend.tools.ToolContextKeys;
import zas.admin.zec.backend.config.properties.DocumentToolProperties;
import zas.admin.zec.backend.config.properties.MemoryProperties;
import zas.admin.zec.backend.persistence.repository.ConversationSummaryRepository;
import org.springframework.context.ApplicationEventPublisher;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;
import zas.admin.zec.backend.persistence.repository.ConversationDossierRepository;
import zas.admin.zec.backend.prompts.PromptId;
import zas.admin.zec.backend.prompts.PromptRegistry;
import zas.admin.zec.backend.rag.CitationRefs;
import zas.admin.zec.backend.rag.CitationStreamFilter;
import zas.admin.zec.backend.rag.ConsultedSource;
import zas.admin.zec.backend.rag.TurnStatus;
import zas.admin.zec.backend.rag.TurnTrace;
import zas.admin.zec.backend.rag.token.CitationToken;
import zas.admin.zec.backend.rag.token.SourceToken;
import zas.admin.zec.backend.rag.token.TextToken;
import zas.admin.zec.backend.rag.token.Token;
import zas.admin.zec.backend.rag.token.TurnTraceToken;
import zas.admin.zec.backend.actions.artifact.Artifact;
import zas.admin.zec.backend.actions.artifact.ArtifactService;
import zas.admin.zec.backend.tools.ArtifactTool;
import zas.admin.zec.backend.tools.ConversationAttachmentTool;
import zas.admin.zec.backend.tools.MailTool;
import zas.admin.zec.backend.tools.PresentationTool;
import zas.admin.zec.backend.tools.TranslationTool;
import zas.admin.zec.backend.tools.DocumentTool;
import zas.admin.zec.backend.tools.RAGTool;
import zas.admin.zec.backend.tools.WorkspaceInferenceMonitoringService;
import zas.admin.zec.backend.tools.mcp.McpToolProvider;

import java.time.Duration;
import java.time.LocalDateTime;
import java.util.Arrays;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicReference;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyString;
import static org.mockito.Mockito.*;

/**
 * Tour complet de {@link RAGChatService} avec un modèle simulé (sans appel de tool) : prompt envoyé au modèle,
 * retrait de {@code <turn_meta>}, sources affichées selon {@code used}, trace du tour.
 */
class RAGChatServiceTest {

    private static final PromptRegistry PROMPTS = new PromptRegistry();
    private static final ArtifactTool ARTIFACT_TOOL = new ArtifactTool(mock(ArtifactService.class));
    private static final PresentationTool PRESENTATION_TOOL = new PresentationTool(mock(ArtifactService.class));

    private final ChatModel chatModel = mock(ChatModel.class);
    private final McpToolProvider mcpToolProvider = mock(McpToolProvider.class);
    private final ConversationDossierRepository dossierRepository = mock(ConversationDossierRepository.class);
    private final ArtifactService artifactService = mock(ArtifactService.class);
    private final MailTool mailTool = mock(MailTool.class);
    private final RAGChatService service = service(new ToolApprovalService(new ToolApprovalProperties(List.of(),
            Duration.ofSeconds(1), List.of(), List.of(MailTool.NAME), null)));

    private RAGChatService service(ToolApprovalService approvals) {
        return new RAGChatService(ChatClientConfig.builder(chatModel, ObservationRegistry.NOOP), mock(RAGTool.class), mock(DocumentTool.class),
                mock(ConversationAttachmentTool.class), mock(TranslationTool.class), ARTIFACT_TOOL, PRESENTATION_TOOL,
                mailTool, mock(WorkspaceInferenceMonitoringService.class),
                new DocumentToolProperties(10), mock(AttachmentRepository.class), approvals, PROMPTS,
                new ConversationMemory(new MemoryProperties(12000, 0.6, true), mock(ConversationSummaryRepository.class),
                       ChatClientConfig.builder(chatModel, ObservationRegistry.NOOP), PROMPTS, mock(ApplicationEventPublisher.class)),
                mcpToolProvider, dossierRepository, artifactService);
    }

    private static final ConsultedSource PROCESS = new ConsultedSource("p", "business_process", "business_process",
            "Processus P", "https://bpanda/p", null, null, "2026.03.02", "Brouillon", "BP-1", null, List.of());
    private static final ConsultedSource CHUNK = new ConsultedSource("a", "documentation", null, "Mémento",
            "https://x/memento", "3", null, null, null, "D", "0", List.of());

    private static final List<Message> HISTORY = List.of(
            new Message(null, null, "conv", null, "fr", "Comment traiter un décès ?", "USER", null, null, LocalDateTime.now(), null),
            new Message(null, null, "conv", null, "fr", "Voici les étapes…", "LLM", List.of(), List.of(), LocalDateTime.now(), "CSC",
                    new TurnTrace(TurnStatus.ANSWER, List.of(PROCESS, CHUNK))));

    private static Question question(String workspace) {
        return new Question("Résume ta réponse.", "fr", workspace, "DETAILED", "COMPLETE", "conv", true, null);
    }

    private static ChatResponse chunk(String text) {
        if (text.startsWith("usage:")) {   // dernier chunk d'un appel : usage seul
            String[] t = text.substring(6).split("/");
            return new ChatResponse(List.of(new Generation(new AssistantMessage(""))),
                    ChatResponseMetadata.builder().usage(new DefaultUsage(Integer.parseInt(t[0]), Integer.parseInt(t[1]))).build());
        }
        return new ChatResponse(List.of(new Generation(new AssistantMessage(text))));
    }

    private List<Token> answer(Question question, String... modelChunks) {
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.fromArray(modelChunks).map(RAGChatServiceTest::chunk));
        return service.answer(question, "user-1", HISTORY).collectList().block(Duration.ofSeconds(10));
    }

    private Prompt sentPrompt() {
        var captor = ArgumentCaptor.forClass(Prompt.class);
        verify(chatModel, atLeastOnce()).stream(captor.capture());
        return captor.getValue();
    }

    private static String text(Prompt prompt, MessageType type) {
        var messages = prompt.getInstructions().stream().filter(m -> m.getMessageType() == type).toList();
        return messages.getLast().getText();
    }

    @Test
    void usedIdsDriveTheDisplayedSourcesAndTheTagIsStripped() {
        var tokens = answer(question(""), "Résumé en 3 points.", "\n<turn_meta status=\"answer\" used=\"p\"/>",
                "usage:2400/120");

        String visible = tokens.stream().filter(TextToken.class::isInstance).map(Token::content).collect(Collectors.joining());
        assertEquals("Résumé en 3 points.\n", visible);

        var sources = tokens.stream().filter(SourceToken.class::isInstance).map(SourceToken.class::cast).toList();
        assertEquals(List.of("p"), sources.stream().map(SourceToken::documentId).toList());

        var trace = tokens.stream().filter(TurnTraceToken.class::isInstance).map(t -> ((TurnTraceToken) t).trace())
                .filter(t -> t.status() == TurnStatus.ANSWER)
                .findFirst().orElseThrow();
        assertEquals(TurnStatus.ANSWER, trace.status());
        // "p" vient d'un tour précédent : classé comme repris.
        assertEquals(List.of("p"), trace.used().declared());
        assertEquals(List.of("p"), trace.used().reused());
        assertTrue(trace.used().current().isEmpty());
        assertTrue(trace.sources().isEmpty());
        assertTrue(trace.toolCalls().isEmpty());
        // Usage relevé dans le flux : un appel LLM.
        assertEquals(1, trace.usage().agentCalls().size());
        assertEquals(2400, trace.usage().agentCalls().getFirst().promptTokens());
        assertEquals(1, trace.usage().toMap().get("llm_calls"));
        // Version du prompt système tracée ; pas de consigne de workspace (non choisi par l'utilisateur).
        assertEquals(Map.of("agentic-system/fr", PROMPTS.get(PromptId.AGENTIC_SYSTEM, "fr").version()), trace.prompts());
    }

    @Test
    void bracketsAreKeptWhenNoExtractWasReadAndNewCitationsPrecedeTheirText() {
        var tokens = answer(question(""), "Voir [1].", "<turn_meta status=\"answer\" used=\"\"/>");
        String visible = tokens.stream().filter(TextToken.class::isInstance).map(Token::content).collect(Collectors.joining());
        assertEquals("Voir [1].", visible);

        var refs = new CitationRefs();
        refs.refFor("a");
        var filter = new CitationStreamFilter(refs, ref -> refs.idFor(ref).map(id -> CHUNK));
        var emitted = RAGChatService.textWithCitations(filter.accept("Délai [1]."), filter);

        assertEquals(2, emitted.size());
        var citation = assertInstanceOf(CitationToken.class, emitted.getFirst());
        assertEquals(1, citation.number());
        assertEquals(1, citation.source().citation());
        assertEquals("a", citation.source().documentId());
        assertEquals("Délai [^1].", emitted.get(1).content());
        assertEquals(1, RAGChatService.textWithCitations("suite", filter).size());
        // Texte retenu par le filtre (marqueur incomplet) : pas de jeton vide.
        assertTrue(RAGChatService.textWithCitations(filter.accept("[1"), filter).isEmpty());
    }

    @Test
    void onlyCompleteConversationsAreSupported() {
        assertTrue(service.supports(ConversationType.COMPLETE));
        Arrays.stream(ConversationType.values()).filter(type -> type != ConversationType.COMPLETE)
                .forEach(type -> assertFalse(service.supports(type), type.name()));
    }

    /** F28 : documents et présentations de la conversation annoncés à l'agent, sans contenu, sur la question courante. */
    @Test
    void conversationArtifactsArePrefixedToTheCurrentQuestion() {
        var documentId = UUID.fromString("00000000-0000-0000-0000-000000000001");
        var presentationId = UUID.fromString("00000000-0000-0000-0000-000000000002");
        when(artifactService.list("user-1", "conv")).thenReturn(List.of(
                new Artifact(documentId, "user-1", "conv", Artifact.DOCUMENT, "Note \"rentes\"", null, null, null),
                new Artifact(presentationId, "user-1", "conv", Artifact.PRESENTATION, "Rentes", null, null, null)));

        answer(question(""), "Réponse.<turn_meta status=\"answer\" used=\"\"/>");

        assertTrue(text(sentPrompt(), MessageType.USER).contains("""
                <conversation_artifacts>
                - type=document; id=00000000-0000-0000-0000-000000000001; title="Note 'rentes'"
                - type=presentation; id=00000000-0000-0000-0000-000000000002; title="Rentes"
                </conversation_artifacts>

                Résume ta réponse."""), text(sentPrompt(), MessageType.USER));
    }

    /**
     * Tour avec appel de tool simulé (le modèle simulé invoque lui-même le callback reçu) : jeton utilisateur transmis
     * au tool, citation résolue vers l'extrait lu, source affichée, workspace résolu, appel tracé.
     */
    @Test
    void toolCallFeedsCitationsSourcesWorkspaceAndTrace() {
        var ragTool = mock(RAGTool.class);
        var monitoring = mock(WorkspaceInferenceMonitoringService.class);
        var withTool = new RAGChatService(ChatClientConfig.builder(chatModel, ObservationRegistry.NOOP), ragTool,
                mock(DocumentTool.class), mock(ConversationAttachmentTool.class), mock(TranslationTool.class), ARTIFACT_TOOL, PRESENTATION_TOOL, mock(MailTool.class), monitoring,
                new DocumentToolProperties(10), mock(AttachmentRepository.class),
                new ToolApprovalService(new ToolApprovalProperties(List.of(), Duration.ofSeconds(1))), PROMPTS,
                new ConversationMemory(new MemoryProperties(12000, 0.6, true), mock(ConversationSummaryRepository.class),
                        ChatClientConfig.builder(chatModel, ObservationRegistry.NOOP), PROMPTS,
                        mock(ApplicationEventPublisher.class)), mock(McpToolProvider.class),
                mock(ConversationDossierRepository.class), mock(ArtifactService.class));
        var document = new Document("doc-1", "La rente est versée chaque mois.",
                Map.of("title", "Mémento rentes", "url", "https://x/rentes", "source", "memento"));
        Map<String, Object> seenContext = new HashMap<>();
        when(ragTool.searchSocialInsuranceDocumentation(anyString(), any())).thenAnswer(invocation -> {
            ToolContext context = invocation.getArgument(1);
            seenContext.putAll(context.getContext());
            @SuppressWarnings("unchecked")
            var documents = (List<Document>) context.getContext().get(ToolContextKeys.CTX_RETRIEVED_DOCUMENTS);
            documents.add(document);
            @SuppressWarnings("unchecked")
            var workspace = (AtomicReference<String>) context.getContext().get(ToolContextKeys.CTX_RESOLVED_WORKSPACE);
            workspace.set("RENTES");
            int ref = ((CitationRefs) context.getContext().get(ToolContextKeys.CTX_CITATION_REFS)).refFor("doc-1");
            return "<document id=\"doc-1\" ref=\"" + ref + "\">...</document>";
        });
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenAnswer(invocation -> {
            Prompt prompt = invocation.getArgument(0);
            var options = (ToolCallingChatOptions) prompt.getOptions();
            var callback = options.getToolCallbacks().stream()
                    .filter(c -> c.getToolDefinition().name().equals(RAGTool.TOOL_NAME))
                    .findFirst().orElseThrow();
            String result = callback.call("{\"query\":\"Quand la rente est-elle versée ?\"}",
                    new ToolContext(options.getToolContext()));
            // Résultat converti en JSON par le callback.
            assertTrue(result.contains("ref=\\\"1\\\""), result);
            return Flux.just("Chaque mois [1].", "<turn_meta status=\"answer\" used=\"doc-1\"/>")
                    .map(RAGChatServiceTest::chunk);
        });

        var tokens = withTool.answer(question("RENTES"), "user-1", HISTORY)
                .contextWrite(Context.of(UserToken.CONTEXT_KEY, "Bearer jeton"))
                .collectList().block(Duration.ofSeconds(10));

        assertEquals("Bearer jeton", seenContext.get(ToolContextKeys.CTX_USER_TOKEN));
        assertEquals("RENTES", seenContext.get(ToolContextKeys.CTX_WORKSPACE));
        assertEquals("Résume ta réponse.", seenContext.get(ToolContextKeys.CTX_ORIGINAL_QUESTION));
        verify(monitoring).recordCorrection("user-1", "conv", "Résume ta réponse.", "RENTES");

        String visible = tokens.stream().filter(TextToken.class::isInstance).map(Token::content)
                .collect(Collectors.joining());
        assertEquals("Chaque mois [^1].", visible);
        var citation = tokens.stream().filter(CitationToken.class::isInstance).map(CitationToken.class::cast)
                .findFirst().orElseThrow();
        assertEquals(1, citation.number());
        assertEquals("doc-1", citation.source().documentId());
        // La citation précède le texte qui porte son marqueur.
        assertTrue(tokens.indexOf(citation) < tokens.indexOf(tokens.stream()
                .filter(t -> t instanceof TextToken && t.content().contains("[^1]")).findFirst().orElseThrow()));
        assertTrue(tokens.stream().filter(SourceToken.class::isInstance).map(SourceToken.class::cast)
                .anyMatch(s -> "doc-1".equals(s.documentId())));
        var workspace = assertInstanceOf(WorkspaceToken.class, tokens.getLast());
        assertEquals("RENTES", workspace.name());

        var trace = tokens.stream().filter(TurnTraceToken.class::isInstance).map(t -> ((TurnTraceToken) t).trace())
                .filter(t -> t.status() == TurnStatus.ANSWER).findFirst().orElseThrow();
        assertEquals(1, trace.toolCalls().size());
        assertEquals(RAGTool.TOOL_NAME, trace.toolCalls().getFirst().tool());
        assertEquals(Map.of(1, "doc-1"), trace.citations().refs());
        assertEquals(List.of(new TurnCitations.Cited(1, 1, "doc-1")), trace.citations().cited());
    }

    /** Sans jeton utilisateur dans le contexte Reactor, aucun jeton n'est transmis aux tools. */
    @Test
    void withoutUserTokenNothingIsPassedToTheTools() {
        answer(question(""), "Réponse.<turn_meta status=\"answer\" used=\"\"/>");

        var options = (ToolCallingChatOptions) sentPrompt().getOptions();
        assertFalse(options.getToolContext().containsKey(ToolContextKeys.CTX_USER_TOKEN));
        assertEquals("", options.getToolContext().get(ToolContextKeys.CTX_WORKSPACE));
        assertTrue(options.getToolCallbacks().stream()
                .anyMatch(c -> RAGTool.TOOL_NAME.equals(c.getToolDefinition().name())));
        // zia-translation non configuré : pas de tools de traduction (F7).
        assertTrue(options.getToolCallbacks().stream()
                .noneMatch(c -> c.getToolDefinition().name().startsWith("translate_")));
        // F4a, F24a : outils des documents et des présentations toujours offerts.
        assertTrue(options.getToolCallbacks().stream().map(c -> c.getToolDefinition().name()).toList()
                .containsAll(List.of("create_document", "read_document", "edit_document", "create_presentation",
                        "read_presentation", "edit_presentation")));
    }

    /** F7 : zia-translation configuré, les tools de traduction sont offerts et leurs règles suivent le prompt système. */
    @Test
    void translationToolsAreOfferedWithTheirRulesWhenTheServiceIsConfigured() {
        var translationTool = mock(TranslationTool.class);
        when(translationTool.available()).thenReturn(true);
        var withTranslation = new RAGChatService(ChatClientConfig.builder(chatModel, ObservationRegistry.NOOP),
                mock(RAGTool.class), mock(DocumentTool.class), mock(ConversationAttachmentTool.class), translationTool, ARTIFACT_TOOL,
                PRESENTATION_TOOL, mailTool,
                mock(WorkspaceInferenceMonitoringService.class), new DocumentToolProperties(10),
                mock(AttachmentRepository.class),
                new ToolApprovalService(new ToolApprovalProperties(List.of(), Duration.ofSeconds(1))), PROMPTS,
                new ConversationMemory(new MemoryProperties(12000, 0.6, true), mock(ConversationSummaryRepository.class),
                        ChatClientConfig.builder(chatModel, ObservationRegistry.NOOP), PROMPTS,
                        mock(ApplicationEventPublisher.class)), mcpToolProvider, dossierRepository,
                mock(ArtifactService.class));
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just("Réponse.<turn_meta status=\"answer\" used=\"\"/>")
                .map(RAGChatServiceTest::chunk));

        var tokens = withTranslation.answer(question(""), "user-1", HISTORY).collectList().block(Duration.ofSeconds(10));

        Prompt prompt = sentPrompt();
        assertEquals(PROMPTS.get(PromptId.AGENTIC_SYSTEM, "fr").render("response_format", "COMPLETE").strip()
                        + "\n\n" + PROMPTS.get(PromptId.TRANSLATION_RULES, "fr").render(Map.of()).strip(),
                text(prompt, MessageType.SYSTEM));
        var names = ((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks().stream()
                .map(c -> c.getToolDefinition().name()).toList();
        assertTrue(names.containsAll(List.of("translate_text", "translate_file")), names.toString());
        assertFalse(names.contains(MailTool.NAME), names.toString());
        var trace = tokens.stream().filter(TurnTraceToken.class::isInstance)
                .map(t -> ((TurnTraceToken) t).trace()).reduce((first, last) -> last).orElseThrow();
        assertTrue(trace.prompts().containsKey("translation-rules/fr"), trace.prompts().toString());
    }

    /** F25b : l'utilisateur a une adresse validée, l'envoi de mails est offert et ses règles suivent le prompt système. */
    @Test
    void mailToolIsOfferedWithItsRulesToAUserWithAValidatedAddress() {
        when(mailTool.available("user-1")).thenReturn(true);
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just("Réponse.<turn_meta status=\"answer\" used=\"\"/>")
                .map(RAGChatServiceTest::chunk));

        var tokens = service.answer(question(""), "user-1", HISTORY).collectList().block(Duration.ofSeconds(10));

        Prompt prompt = sentPrompt();
        assertEquals(PROMPTS.get(PromptId.AGENTIC_SYSTEM, "fr").render("response_format", "COMPLETE").strip()
                        + "\n\n" + PROMPTS.get(PromptId.MAIL_RULES, "fr").render(Map.of()).strip(),
                text(prompt, MessageType.SYSTEM));
        var names = ((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks().stream()
                .map(c -> c.getToolDefinition().name()).toList();
        assertTrue(names.contains(MailTool.NAME), names.toString());
        var trace = tokens.stream().filter(TurnTraceToken.class::isInstance)
                .map(t -> ((TurnTraceToken) t).trace()).reduce((first, last) -> last).orElseThrow();
        assertTrue(trace.prompts().containsKey("mail-rules/fr"), trace.prompts().toString());
    }

    /** F25b : sans approbation modifiable de l'envoi (configuration), l'outil n'est jamais offert, même adresse validée. */
    @Test
    void mailToolIsNotOfferedWithoutEditableApproval() {
        when(mailTool.available("user-1")).thenReturn(true);
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just("Réponse.<turn_meta status=\"answer\" used=\"\"/>")
                .map(RAGChatServiceTest::chunk));

        service(new ToolApprovalService(new ToolApprovalProperties(List.of(), Duration.ofSeconds(1))))
                .answer(question(""), "user-1", HISTORY).collectList().block(Duration.ofSeconds(10));

        Prompt prompt = sentPrompt();
        assertFalse(text(prompt, MessageType.SYSTEM).contains(
                PROMPTS.get(PromptId.MAIL_RULES, "fr").render(Map.of()).strip()), "pas de règles d'envoi");
        var names = ((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks().stream()
                .map(c -> c.getToolDefinition().name()).toList();
        assertFalse(names.contains(MailTool.NAME), names.toString());
    }

    /** Outils zia-mcp (V1a) : découverts avec le jeton et la langue du tour, ajoutés aux tools natifs, sans doublon. */
    @Test
    void mcpToolsAreAddedToTheNativeToolsOfTheTurn() {
        ToolCallback mcpTool = mock(ToolCallback.class);
        when(mcpTool.getToolDefinition()).thenReturn(ToolDefinition.builder().name("list_insured_documents")
                .description("d").inputSchema("{}").build());
        ToolCallback homonym = mock(ToolCallback.class);
        when(homonym.getToolDefinition()).thenReturn(ToolDefinition.builder().name(RAGTool.TOOL_NAME)
                .description("d").inputSchema("{}").build());
        when(mcpToolProvider.toolCallbacks("Bearer jwt", "fr")).thenReturn(List.of(mcpTool, homonym));
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just("Réponse.<turn_meta status=\"answer\" used=\"\"/>")
                .map(RAGChatServiceTest::chunk));

        service.answer(question(""), "user-1", HISTORY)
                .contextWrite(Context.of(UserToken.CONTEXT_KEY, "Bearer jwt", DossierAccess.CONTEXT_KEY, true))
                .collectList().block(Duration.ofSeconds(10));

        var names = ((ToolCallingChatOptions) sentPrompt().getOptions()).getToolCallbacks().stream()
                .map(c -> c.getToolDefinition().name()).toList();
        assertEquals(1, names.stream().filter("list_insured_documents"::equals).count());
        assertEquals(1, names.stream().filter(RAGTool.TOOL_NAME::equals).count());
        assertEquals("list_insured_documents", names.getLast());
    }

    /**
     * F9a : l'outil des documents d'un assuré offert, ses règles suivent le prompt système et les NAVS de la question
     * sont annoncés dans {@code <detected_navs>}, juste avant la question.
     */
    @Test
    void insuredDocumentsToolAddsItsRulesAndAnnouncesTheNavsOfTheQuestion() {
        ToolCallback mcpTool = mock(ToolCallback.class);
        when(mcpTool.getToolDefinition()).thenReturn(ToolDefinition.builder().name("list_insured_documents")
                .description("d").inputSchema("{}").build());
        when(mcpToolProvider.toolCallbacks("******", "de")).thenReturn(List.of(mcpTool));
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just("Antwort.<turn_meta status=\"answer\" used=\"\"/>")
                .map(RAGChatServiceTest::chunk));
        String query = "Dokumente von 756.1234.5678.97 und 7569217076980 ?";

        var tokens = service.answer(new Question(query, "de", "", "DETAILED", "COMPLETE", "conv", true, null),
                        "user-1", HISTORY)
                .contextWrite(Context.of(UserToken.CONTEXT_KEY, "******", DossierAccess.CONTEXT_KEY, true))
                .collectList().block(Duration.ofSeconds(10));

        Prompt prompt = sentPrompt();
        assertEquals(PROMPTS.get(PromptId.AGENTIC_SYSTEM, "de").render("response_format", "COMPLETE").strip()
                        + "\n\n" + PROMPTS.get(PromptId.INSURED_DOCUMENTS_RULES, "de").render(Map.of()).strip(),
                text(prompt, MessageType.SYSTEM));
        assertTrue(text(prompt, MessageType.USER).endsWith("""
                <detected_navs>
                - navs="756.1234.5678.97"; status=valid
                - navs="756.9217.0769.80"; status=invalid
                </detected_navs>

                """ + query), text(prompt, MessageType.USER));
        var trace = tokens.stream().filter(TurnTraceToken.class::isInstance)
                .map(t -> ((TurnTraceToken) t).trace()).reduce((first, last) -> last).orElseThrow();
        assertEquals(Set.of("agentic-system/de", "insured-documents-rules/de"), trace.prompts().keySet());
    }

    /** F9a : sans l'outil des documents d'un assuré, ni ses règles ni les NAVS de la question ne sont transmis. */
    @Test
    void withoutTheInsuredDocumentsToolTheNavsAreNotAnnounced() {
        when(dossierRepository.findNavs("user-1", "conv")).thenReturn(Optional.of("756.1234.5678.97"));
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just("Réponse.<turn_meta status=\"answer\" used=\"\"/>")
                .map(RAGChatServiceTest::chunk));

        service.answer(new Question("Documents de 756.1234.5678.97 ?", "fr", "", "DETAILED", "COMPLETE", "conv", true,
                null), "user-1", HISTORY).collectList().block(Duration.ofSeconds(10));

        Prompt prompt = sentPrompt();
        assertFalse(text(prompt, MessageType.USER).contains("<detected_navs>"));
        assertFalse(text(prompt, MessageType.USER).contains("<conversation_dossier"));
        assertFalse(text(prompt, MessageType.SYSTEM).contains("list_insured_documents"));
    }

    /**
     * F9g : sans rôle Gaime dans le jeton Blue, les outils des dossiers publiés par zia-mcp ne sont pas offerts, ni
     * leurs règles, ni le dossier épinglé, ni les NAVS de la question.
     */
    @Test
    void withoutDossierAccessTheInsuredDocumentToolsAreNotOffered() {
        var tools = List.of(mcpTool("list_insured_documents"), mcpTool("read_insured_document"));
        when(mcpToolProvider.toolCallbacks("******", "fr")).thenReturn(tools);
        when(dossierRepository.findNavs("user-1", "conv")).thenReturn(Optional.of("756.1234.5678.97"));
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just("Réponse.<turn_meta status=\"answer\" used=\"\"/>")
                .map(RAGChatServiceTest::chunk));

        service.answer(new Question("Documents de 756.1234.5678.97 ?", "fr", "", "DETAILED", "COMPLETE", "conv", true,
                        null), "user-1", HISTORY)
                .contextWrite(Context.of(UserToken.CONTEXT_KEY, "******"))
                .collectList().block(Duration.ofSeconds(10));

        Prompt prompt = sentPrompt();
        var names = ((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks().stream()
                .map(c -> c.getToolDefinition().name()).toList();
        assertFalse(names.contains("list_insured_documents"), names.toString());
        assertFalse(names.contains("read_insured_document"), names.toString());
        assertFalse(text(prompt, MessageType.SYSTEM).contains("list_insured_documents"));
        assertFalse(text(prompt, MessageType.USER).contains("<detected_navs>"));
        assertFalse(text(prompt, MessageType.USER).contains("<conversation_dossier"));
    }

    /** F9c : le dossier épinglé à la conversation est annoncé avant les NAVS de la question. */
    @Test
    void insuredDocumentsToolAnnouncesTheDossierPinnedToTheConversation() {
        ToolCallback mcpTool = mock(ToolCallback.class);
        when(mcpTool.getToolDefinition()).thenReturn(ToolDefinition.builder().name("list_insured_documents")
                .description("d").inputSchema("{}").build());
        when(mcpToolProvider.toolCallbacks(null, "fr")).thenReturn(List.of(mcpTool));
        when(dossierRepository.findNavs("user-1", "conv")).thenReturn(Optional.of("756.1234.5678.97"));
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just("Réponse.<turn_meta status=\"answer\" used=\"\"/>")
                .map(RAGChatServiceTest::chunk));
        String query = "Et pour 756.9217.0769.80 ?";

        service.answer(new Question(query, "fr", "", "DETAILED", "COMPLETE", "conv", true, null), "user-1", HISTORY)
                .contextWrite(Context.of(DossierAccess.CONTEXT_KEY, true))
                .collectList().block(Duration.ofSeconds(10));

        assertTrue(text(sentPrompt(), MessageType.USER).endsWith("""
                <conversation_dossier navs="756.1234.5678.97"/>

                <detected_navs>
                - navs="756.9217.0769.80"; status=invalid
                </detected_navs>

                """ + query), text(sentPrompt(), MessageType.USER));
    }

    /** F9e : avec la liste des documents, l'outil de lecture d'un document ajoute ses règles après celles de la liste. */
    @Test
    void documentReadingToolAddsItsRulesAfterThoseOfTheInsuredDocumentsTool() {
        var tools = List.of(mcpTool("list_insured_documents"), mcpTool("read_insured_document"));
        when(mcpToolProvider.toolCallbacks("******", "it")).thenReturn(tools);
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just("Risposta.<turn_meta status=\"answer\" used=\"\"/>")
                .map(RAGChatServiceTest::chunk));

        var tokens = service.answer(new Question("Riassumi la decisione", "it", "", "DETAILED", "COMPLETE", "conv",
                        true, null), "user-1", HISTORY)
                .contextWrite(Context.of(UserToken.CONTEXT_KEY, "******", DossierAccess.CONTEXT_KEY, true))
                .collectList().block(Duration.ofSeconds(10));

        assertEquals(PROMPTS.get(PromptId.AGENTIC_SYSTEM, "it").render("response_format", "COMPLETE").strip()
                        + "\n\n" + PROMPTS.get(PromptId.INSURED_DOCUMENTS_RULES, "it").render(Map.of()).strip()
                        + "\n\n" + PROMPTS.get(PromptId.INSURED_DOCUMENT_READING_RULES, "it").render(Map.of()).strip(),
                text(sentPrompt(), MessageType.SYSTEM));
        var trace = tokens.stream().filter(TurnTraceToken.class::isInstance)
                .map(t -> ((TurnTraceToken) t).trace()).reduce((first, last) -> last).orElseThrow();
        assertEquals(Set.of("agentic-system/it", "insured-documents-rules/it", "insured-document-reading-rules/it"),
                trace.prompts().keySet());
    }

    /** F9e : sans la liste des documents (source des external_id), l'outil de lecture n'est pas offert, ni ses règles. */
    @Test
    void documentReadingToolWithoutTheInsuredDocumentsToolIsNotOffered() {
        var tools = List.of(mcpTool("read_insured_document"));
        when(mcpToolProvider.toolCallbacks("******", "fr")).thenReturn(tools);
        when(chatModel.getOptions()).thenReturn(ToolCallingChatOptions.builder().build());
        when(chatModel.stream(any(Prompt.class))).thenReturn(Flux.just("Réponse.<turn_meta status=\"answer\" used=\"\"/>")
                .map(RAGChatServiceTest::chunk));

        service.answer(question(""), "user-1", HISTORY)
                .contextWrite(Context.of(UserToken.CONTEXT_KEY, "******", DossierAccess.CONTEXT_KEY, true))
                .collectList().block(Duration.ofSeconds(10));

        Prompt prompt = sentPrompt();
        assertEquals(PROMPTS.get(PromptId.AGENTIC_SYSTEM, "fr").render("response_format", "COMPLETE"),
                text(prompt, MessageType.SYSTEM));
        assertTrue(((ToolCallingChatOptions) prompt.getOptions()).getToolCallbacks().stream()
                .noneMatch(callback -> "read_insured_document".equals(callback.getToolDefinition().name())));
    }

    private static ToolCallback mcpTool(String name) {
        ToolCallback tool = mock(ToolCallback.class);
        when(tool.getToolDefinition()).thenReturn(ToolDefinition.builder().name(name)
                .description("d").inputSchema("{}").build());
        return tool;
    }

    @Test
    void forcedWorkspaceDirectiveGoesIntoTheCurrentUserMessageNotTheSystemPrompt() {
        var forcedTokens = answer(question("CSC"), "Réponse.<turn_meta status=\"answer\" used=\"\"/>");
        Prompt forced = sentPrompt();
        clearInvocations(chatModel);
        answer(question(""), "Réponse.<turn_meta status=\"answer\" used=\"\"/>");
        Prompt normal = sentPrompt();

        String expectedSystem = PROMPTS.get(PromptId.AGENTIC_SYSTEM, "fr").render("response_format", "COMPLETE");
        assertEquals(expectedSystem, text(forced, MessageType.SYSTEM));
        assertEquals(text(normal, MessageType.SYSTEM), text(forced, MessageType.SYSTEM));

        String user = text(forced, MessageType.USER);
        assertTrue(user.startsWith("<retrieved_sources turn=\"1\">"), user);
        assertTrue(user.contains("<consigne_prioritaire>"), user);
        assertTrue(user.contains("« CSC »"), user);
        assertTrue(user.endsWith("</consigne_prioritaire>\n\nRésume ta réponse."), user);
        assertFalse(text(normal, MessageType.USER).contains("<consigne_prioritaire>"));

        var forcedTrace = forcedTokens.stream().filter(TurnTraceToken.class::isInstance)
                .map(t -> ((TurnTraceToken) t).trace()).findFirst().orElseThrow();
        assertEquals(Set.of("agentic-system/fr", "forced-retrieval-directive/fr"), forcedTrace.prompts().keySet());
    }
}
