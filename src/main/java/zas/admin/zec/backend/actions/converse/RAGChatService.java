package zas.admin.zec.backend.actions.converse;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.client.ChatClient;
import org.springframework.ai.document.Document;
import org.springframework.ai.support.ToolCallbacks;
import org.springframework.ai.tool.ToolCallback;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Service;
import reactor.core.publisher.Flux;
import reactor.core.publisher.Mono;
import reactor.core.publisher.Sinks;
import reactor.core.scheduler.Schedulers;
import zas.admin.zec.backend.actions.artifact.Artifact;
import zas.admin.zec.backend.actions.artifact.ArtifactService;
import zas.admin.zec.backend.config.ChatClientConfig;
import zas.admin.zec.backend.config.properties.DocumentToolProperties;
import zas.admin.zec.backend.config.security.DossierAccess;
import zas.admin.zec.backend.config.security.UserToken;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository.AttachmentSummary;
import zas.admin.zec.backend.persistence.repository.ConversationDossierRepository;
import zas.admin.zec.backend.prompts.Prompt;
import zas.admin.zec.backend.prompts.PromptId;
import zas.admin.zec.backend.prompts.PromptRegistry;
import zas.admin.zec.backend.rag.CitationRefs;
import zas.admin.zec.backend.rag.CitationStreamFilter;
import zas.admin.zec.backend.rag.ConsultedSource;
import zas.admin.zec.backend.rag.TurnCitations;
import zas.admin.zec.backend.rag.TurnMetaStreamFilter;
import zas.admin.zec.backend.rag.TurnTrace;
import zas.admin.zec.backend.rag.TurnUsage;
import zas.admin.zec.backend.rag.UsageTracker;
import zas.admin.zec.backend.rag.token.CitationToken;
import zas.admin.zec.backend.rag.token.SourceToken;
import zas.admin.zec.backend.rag.token.TextToken;
import zas.admin.zec.backend.rag.token.Token;
import zas.admin.zec.backend.rag.token.TurnTraceToken;
import zas.admin.zec.backend.rag.token.WorkspaceToken;
import zas.admin.zec.backend.tools.ArtifactTool;
import zas.admin.zec.backend.tools.ConversationAttachmentTool;
import zas.admin.zec.backend.tools.DocumentTool;
import zas.admin.zec.backend.tools.MailTool;
import zas.admin.zec.backend.tools.PresentationTool;
import zas.admin.zec.backend.tools.RAGTool;
import zas.admin.zec.backend.tools.ToolApprovalService;
import zas.admin.zec.backend.tools.ToolCallRecorder;
import zas.admin.zec.backend.tools.ToolContextKeys;
import zas.admin.zec.backend.tools.TranslationTool;
import zas.admin.zec.backend.tools.WorkspaceInferenceMonitoringService;
import zas.admin.zec.backend.tools.mcp.McpToolProvider;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

/**
 * Stratégie {@link ChatService} "fonctionnalités complètes" : un unique {@link ChatClient} auquel
 * sont attribués les tools {@link RAGTool} (recherche documentaire sémantique), {@link DocumentTool}
 * (récupération exacte par métadonnées : liens sortants, chunks voisins, processus métier) et
 * {@link ConversationAttachmentTool} (pièces jointes), {@link ArtifactTool} (documents, F4a), {@link PresentationTool} (présentations, F24a), {@link MailTool} (envoi de mails, F25b, si l'utilisateur a une adresse validée) et {@link TranslationTool} (traduction, F7) si zia-translation est
 * configuré. Le LLM décide lui-même d'invoquer ces tools via
 * tool-calling, sauf lorsque le workspace est fourni explicitement dans la question (correction d'une
 * inférence précédente) : une consigne prioritaire est alors ajoutée au message utilisateur courant pour rendre
 * l'appel à {@link RAGTool} obligatoire (et non au system prompt, qui reste identique d'un tour à l'autre).
 *
 * <p>Agent unique (F17) : utilisé pour toutes les conversations ({@link ConversationType#COMPLETE}). Le system prompt
 * impose la recherche documentaire pour le domaine officiel (1er pilier, RH, CdC) et laisse le LLM répondre
 * directement aux demandes générales.</p>
 *
 * <p>Les données non fournies par le LLM (userId, langue, workspace, conversationId, budget d'appels)
 * transitent par le {@code ToolContext}. Les documents récupérés par les tools sont collectés via une
 * liste partagée ; en fin de réponse, la balise {@code <turn_meta>} déclarée par l'agent (retirée du
 * flux) détermine les {@link SourceToken} affichés ({@link SourceDisplayPolicy}), et la trace du tour
 * est transmise pour persistance ({@link TurnTraceToken}), avec le journal des appels de tools
 * ({@link ToolCallRecorder}).</p>
 *
 * <p>Mémoire inter-tours : l'historique envoyé est borné par {@link ConversationMemory} (budget de tokens, résumé des
 * tours anciens) ; chaque message utilisateur de l'historique, ainsi que la question courante,
 * est préfixé par le bloc {@code <retrieved_sources>} des documents consultés au tour précédent. La question
 * courante est de plus préfixée par le bloc {@code <conversation_attachments>} (fichiers attachés, sans contenu) :
 * l'agent les lit lui-même via {@code get_attachment_content}, puis par le bloc {@code <conversation_artifacts>}
 * (documents et présentations, sans contenu, F28).</p>
 */
@Slf4j
@Service
public class RAGChatService extends AbstractChatService {

    /** Outil zia-mcp des documents du dossier GED d'un assuré (F9a). */
    static final String INSURED_DOCUMENTS_TOOL = "list_insured_documents";
    /** Outil zia-mcp de lecture d'un document du dossier GED (F9e), utilisable avec la liste des documents. */
    static final String INSURED_DOCUMENT_READING_TOOL = "read_insured_document";

    private final ChatClient internalChatClient;
    /** Callbacks des tools (sans état), créés une fois ; enveloppés à chaque tour par le {@link ToolCallRecorder}. */
    private final ToolCallback[] toolCallbacks;
    /** Tools de traduction offerts (F7) : zia-translation configuré. */
    private final boolean translationTools;
    /** Envoi de mails (F25b), offert seulement à un utilisateur ayant une adresse validée. */
    private final MailTool mailTool;
    private final WorkspaceInferenceMonitoringService workspaceInferenceMonitoringService;
    private final DocumentToolProperties documentToolProperties;
    private final AttachmentRepository attachmentRepository;
    private final PromptRegistry promptRegistry;
    private final ConversationMemory conversationMemory;
    private final ToolApprovalService toolApprovalService;
    /** Outils du serveur MCP zia-mcp (V1a), ajoutés à chaque tour aux tools natifs s'il est joignable. */
    private final McpToolProvider mcpToolProvider;
    /** Dossier d'un assuré épinglé à la conversation (F9c), annoncé à l'agent avec l'outil des documents. */
    private final ConversationDossierRepository conversationDossierRepository;
    /** Artefacts de la conversation (F28), annoncés à l'agent via {@code <conversation_artifacts>}. */
    private final ArtifactService artifactService;

    public RAGChatService(@Qualifier(ChatClientConfig.INTERNAL_CHAT_CLIENT_BUILDER) ChatClient.Builder chatClientBuilder,
                          RAGTool ragTool,
                          DocumentTool documentTool,
                          ConversationAttachmentTool attachmentTool,
                          TranslationTool translationTool,
                          ArtifactTool artifactTool,
                          PresentationTool presentationTool,
                          MailTool mailTool,
                          WorkspaceInferenceMonitoringService workspaceInferenceMonitoringService,
                          DocumentToolProperties documentToolProperties,
                          AttachmentRepository attachmentRepository,
                          ToolApprovalService toolApprovalService,
                          PromptRegistry promptRegistry,
                          ConversationMemory conversationMemory,
                          McpToolProvider mcpToolProvider,
                          ConversationDossierRepository conversationDossierRepository,
                          ArtifactService artifactService) {
        this.internalChatClient = chatClientBuilder.build();
        this.translationTools = translationTool.available();
        this.toolCallbacks = translationTools
                ? ToolCallbacks.from(ragTool, attachmentTool, documentTool, artifactTool, presentationTool, mailTool,
                translationTool)
                : ToolCallbacks.from(ragTool, attachmentTool, documentTool, artifactTool, presentationTool, mailTool);
        this.mailTool = mailTool;
        this.mcpToolProvider = mcpToolProvider;
        this.conversationDossierRepository = conversationDossierRepository;
        this.artifactService = artifactService;
        this.workspaceInferenceMonitoringService = workspaceInferenceMonitoringService;
        this.documentToolProperties = documentToolProperties;
        this.attachmentRepository = attachmentRepository;
        this.promptRegistry = promptRegistry;
        this.conversationMemory = conversationMemory;
        this.toolApprovalService = toolApprovalService;
    }

    @Override
    public boolean supports(ConversationType conversationType) {
        return conversationType == ConversationType.COMPLETE;
    }

    @Override
    public Flux<Token> answer(Question question, String userId, List<Message> conversationHistory) {
        return answer(question, userId, conversationHistory, new AtomicReference<>());
    }

    @Override
    public Flux<Token> answer(Question question, String userId, List<Message> conversationHistory,
                              AtomicReference<ToolCallRecorder> recorderReference) {
        // Jeton Blue de l'utilisateur (T2), posé par le contrôleur dans le contexte Reactor du flux. Les outils zia-mcp
        // (V1a) sont découverts avec ce jeton, hors des threads non bloquants (requête HTTP à l'expiration du cache).
        return Flux.deferContextual(reactorContext -> {
            String userToken = reactorContext.getOrDefault(UserToken.CONTEXT_KEY, null);
            boolean dossierAccess = reactorContext.getOrDefault(DossierAccess.CONTEXT_KEY, false);
            return Mono.fromCallable(() -> mcpToolProvider.toolCallbacks(userToken, question.language()))
                    .subscribeOn(Schedulers.boundedElastic())
                    .flatMapMany(mcpToolCallbacks -> answer(question, userId, conversationHistory, recorderReference,
                            userToken, dossierAccess, mcpToolCallbacks));
        });
    }

    private Flux<Token> answer(Question question, String userId, List<Message> conversationHistory,
                               AtomicReference<ToolCallRecorder> recorderReference, String userToken,
                               boolean dossierAccess, List<ToolCallback> mcpToolCallbacks) {
        // Liste partagée (thread-safe) que le tool alimentera lors d'un éventuel appel.
        List<Document> retrievedDocuments = new CopyOnWriteArrayList<>();

        // Sink partagé (thread-safe) dans lequel les tools émettent des StatusToken
        // avant/pendant leur traitement, pour notifier le frontend en temps réel.
        Sinks.Many<Token> statusSink = Sinks.many().unicast().onBackpressureBuffer();

        // Référence partagée dans laquelle RAGTool dépose le workspace effectivement utilisé
        // (connu dès le départ, ou inféré s'il était absent du contexte).
        AtomicReference<String> resolvedWorkspace = new AtomicReference<>();

        Map<String, Object> toolContext = baseToolContext(question, userId, statusSink);
        toolContext.put(ToolContextKeys.CTX_WORKSPACE, question.workspace());
        toolContext.put(ToolContextKeys.CTX_ORIGINAL_QUESTION, question.query());
        toolContext.put(ToolContextKeys.CTX_RETRIEVED_DOCUMENTS, retrievedDocuments);
        toolContext.put(ToolContextKeys.CTX_RESOLVED_WORKSPACE, resolvedWorkspace);
        toolContext.put(ToolContextKeys.CTX_TOOL_CALL_BUDGET,
                new AtomicInteger(documentToolProperties.maxToolCallsPerTurn()));
        if (userToken != null) {
            toolContext.put(ToolContextKeys.CTX_USER_TOKEN, userToken);
        }

        // Extrait (et masque) la balise <turn_meta> de fin de réponse.
        TurnMetaStreamFilter turnMetaFilter = new TurnMetaStreamFilter();

        // Citations (F2a) : références des extraits lus (attribuées par les tools), résolues dans le texte en [^n].
        CitationRefs citationRefs = new CitationRefs();
        toolContext.put(ToolContextKeys.CTX_CITATION_REFS, citationRefs);
        CitationStreamFilter citationFilter = new CitationStreamFilter(citationRefs, ref -> citationRefs.idFor(ref)
                .flatMap(id -> retrievedDocuments.stream().filter(d -> id.equals(d.getId())).findFirst())
                .map(ConsultedSource::from));

        // Journal des appels de tools du tour (persisté avec la réponse), événements tool_call / tool_result et
        // approbation des tools qui l'exigent (T1).
        ToolCallRecorder toolCallRecorder = new ToolCallRecorder(retrievedDocuments, toolApprovalService);
        recorderReference.set(toolCallRecorder);

        // Tokens du tour : appels de la boucle agentique (flux) et appels LLM faits par les tools.
        UsageTracker usageTracker = new UsageTracker();
        List<TurnUsage.LlmCall> auxiliaryUsage = new CopyOnWriteArrayList<>();
        toolContext.put(ToolContextKeys.CTX_LLM_USAGE, auxiliaryUsage);

        // Versions des prompts utilisés par le tour (agent et tools), tracées avec la réponse.
        Map<String, String> promptVersions = new ConcurrentHashMap<>();
        toolContext.put(ToolContextKeys.CTX_PROMPT_VERSIONS, promptVersions);

        // Un workspace explicitement attaché à la question signale que l'utilisateur a corrigé
        // l'inférence précédente et relance la même question : on renseigne le workspace corrigé
        // dans la ligne de monitoring correspondante, et la recherche documentaire devient obligatoire.
        boolean workspaceProvided = question.workspace() != null && !question.workspace().isBlank();
        if (workspaceProvided) {
            workspaceInferenceMonitoringService.recordCorrection(
                    userId, question.conversationId(), question.query(), question.workspace());
        }

        // F9a : l'outil des documents d'un assuré n'est offert que si zia-mcp le publie, et (F9g) à un utilisateur ayant
        // un rôle Gaime ; ses règles et le bloc <detected_navs> n'accompagnent que les tours où il l'est.
        ToolCallback[] turnTools = turnToolCallbacks(mcpToolCallbacks);
        if (!dossierAccess) {
            turnTools = without(turnTools, INSURED_DOCUMENTS_TOOL);
        }
        boolean insuredDocumentsTool = offers(turnTools, INSURED_DOCUMENTS_TOOL);
        // F9e : la lecture d'un document part d'un external_id de la liste : sans la liste, ni l'outil ni ses règles.
        boolean documentReadingTool = insuredDocumentsTool && offers(turnTools, INSURED_DOCUMENT_READING_TOOL);
        if (!insuredDocumentsTool) {
            turnTools = without(turnTools, INSURED_DOCUMENT_READING_TOOL);
        }
        // F25b/F25d : l'outil de mail n'est offert, avec ses règles, que si les mails sont activés (l'envoi depuis ZIA
        // exige en plus une adresse validée, le brouillon Outlook non) et si chaque mail passe par la relecture de
        // l'utilisateur (approbation modifiable).
        if (!mailTool.available(userId) || !toolApprovalService.isEditable(MailTool.NAME)) {
            turnTools = without(turnTools, MailTool.NAME);
        }
        boolean mailToolOffered = offers(turnTools, MailTool.NAME);

        Flux<Token> textTokens = internalChatClient
                .prompt()
                .system(agenticSystemPrompt(question, mailToolOffered, insuredDocumentsTool, documentReadingTool,
                        toolContext))
                .messages(conversationMemory.window(userId, question.conversationId(), conversationHistory,
                        toPromptMessages(conversationHistory), promptVersions))
                .toolCallbacks(toolCallRecorder.wrap(turnTools))
                .toolContext(toolContext)
                .user(currentUserMessage(question, userId, conversationHistory, workspaceProvided,
                        insuredDocumentsTool, toolContext))
                .stream()
                .chatResponse()
                .doOnNext(usageTracker::accept)
                .map(response -> turnMetaFilter.accept(extractText(response)))
                // La balise <turn_meta> est retirée du flux ; le reliquat éventuel est émis en fin de flux.
                .concatWith(Mono.fromSupplier(turnMetaFilter::flush))
                // Une source citée pour la première fois est annoncée juste avant le texte qui porte son marqueur :
                // filtrage et collecte des citations dans le même mapper séquentiel (le filtre n'est pas thread-safe).
                .concatMapIterable(text -> textWithCitations(citationFilter.accept(text), citationFilter))
                .concatWith(Flux.defer(() -> Flux.fromIterable(
                        textWithCitations(citationFilter.flush(), citationFilter))))
                .doOnComplete(() -> {
                    // La consigne de prompt n'offre pas de garantie stricte : on trace les cas où le
                    // LLM a malgré tout ignoré la recherche documentaire.
                    if (workspaceProvided && resolvedWorkspace.get() == null) {
                        log.warn("Workspace '{}' fourni explicitement mais RAGTool non appelé (conversation {})",
                                question.workspace(), question.conversationId());
                    }
                })
                .doFinally(signal -> statusSink.tryEmitComplete());

        // Les sources ne sont connues qu'après la génération : elles dépendent des documents consultés
        // par les tools et du statut de fin de tour déclaré par l'agent (<turn_meta>).
        Flux<Token> sourceTokens = Flux.defer(() -> {
            var citations = citationFilter.citations();
            var outcome = SourceDisplayPolicy.decide(
                    turnMetaFilter.meta(),
                    retrievedDocuments.stream().map(ConsultedSource::from).toList(),
                    conversationHistory,
                    question.conversationId(),
                    citations);
            return Flux.<Token>fromIterable(outcome.displayed())
                    .concatWithValues(new TurnTraceToken(outcome.trace()
                            .withToolCalls(toolCallRecorder.calls())
                            .withUsage(new TurnUsage(usageTracker.agentCalls(), auxiliaryUsage))
                            .withPrompts(promptVersions)
                            .withCitations(TurnCitations.of(citationRefs, citations))));
        });

        // De même pour le workspace résolu par RAGTool, s'il a été appelé.
        Flux<Token> workspaceToken = Flux.defer(() -> resolvedWorkspace.get() != null
                ? Flux.just(new WorkspaceToken(resolvedWorkspace.get()))
                : Flux.empty());

        Flux<Token> initialTrace = Flux.just(new TurnTraceToken(
                TurnTrace.empty().withPrompts(promptVersions)));

        // statusSink.asFlux() émet les StatusToken produits pendant le tool-calling,
        // avant et pendant que textTokens streame la réponse du LLM.
        return initialTrace.concatWith(statusSink.asFlux().mergeWith(textTokens))
                .concatWith(sourceTokens).concatWith(workspaceToken);
    }

    /**
     * Événements {@link CitationToken} des sources citées pour la première fois dans {@code text} (texte déjà filtré
     * par {@code citationFilter}), puis le texte s'il n'est pas vide.
     */
    static List<Token> textWithCitations(String text, CitationStreamFilter citationFilter) {
        List<Token> tokens = new ArrayList<>();
        for (var citation : citationFilter.drainNewCitations()) {
            tokens.add(new CitationToken(citation.number(),
                    citation.source().toSourceToken().withCitation(citation.number())));
        }
        if (!text.isEmpty()) {
            tokens.add(new TextToken(text));
        }
        return tokens;
    }

    /** Pièces jointes de la conversation (sans contenu), annoncées à l'agent via {@code <conversation_attachments>}. */
    private List<AttachmentSummary> conversationAttachments(Question question, String userId) {
        if (question.conversationId() == null || question.conversationId().isBlank() || userId == null || userId.isBlank()) {
            return List.of();
        }
        return attachmentRepository.findSummariesByConversationIdAndUserIdOrderByIdAsc(question.conversationId(), userId);
    }

    /** Documents et présentations de la conversation (sans contenu), annoncés via {@code <conversation_artifacts>}. */
    private List<Artifact> conversationArtifacts(Question question, String userId) {
        if (question.conversationId() == null || question.conversationId().isBlank() || userId == null || userId.isBlank()) {
            return List.of();
        }
        return artifactService.list(userId, question.conversationId());
    }

    /**
     * Question courante préfixée des blocs ajoutés par le système, dans cet ordre : {@code <retrieved_sources>} du
     * tour précédent, {@code <conversation_attachments>}, {@code <conversation_artifacts>} (F28), si l'outil des documents d'un assuré est offert,
     * {@code <conversation_dossier>} (dossier épinglé à la conversation, F9c) et {@code <detected_navs>} (F9a), puis,
     * si l'utilisateur a choisi le workspace, la consigne prioritaire de recherche obligatoire.
     * Ces blocs ne sont pas persistés et ne concernent que le dernier message : le system prompt et l'historique restent
     * identiques d'un tour à l'autre (prefix caching).
     */
    String currentUserMessage(Question question, String userId, List<Message> conversationHistory,
                              boolean workspaceProvided, boolean insuredDocumentsTool,
                              Map<String, Object> toolContext) {
        String directive = "";
        if (workspaceProvided) {
            Prompt prompt = promptRegistry.get(PromptId.FORCED_RETRIEVAL_DIRECTIVE, question.language());
            ToolContextKeys.recordPrompt(toolContext, prompt);
            directive = prompt.render("workspace", question.workspace()).strip();
        }
        String message = withContextBlock(directive, question.query());
        if (insuredDocumentsTool) {
            message = withContextBlock(NavsDetector.render(question.query()), message);
            message = withContextBlock(conversationDossier(question, userId), message);
        }
        message = withContextBlock(ConversationArtifactsRenderer.render(conversationArtifacts(question, userId)), message);
        message = withContextBlock(ConversationAttachmentsRenderer.render(conversationAttachments(question, userId)), message);
        return withContextBlock(retrievedSourcesForCurrentTurn(conversationHistory), message);
    }

    /** Bloc {@code <conversation_dossier>} du dossier épinglé à la conversation (F9c), vide s'il n'y en a pas. */
    private String conversationDossier(Question question, String userId) {
        return conversationDossierRepository.findNavs(userId, question.conversationId())
                .map(navs -> "<conversation_dossier navs=\"" + navs + "\"/>")
                .orElse("");
    }

    private static boolean offers(ToolCallback[] tools, String name) {
        return Arrays.stream(tools).anyMatch(callback -> name.equals(callback.getToolDefinition().name()));
    }

    private static ToolCallback[] without(ToolCallback[] tools, String name) {
        return Arrays.stream(tools).filter(callback -> !name.equals(callback.getToolDefinition().name()))
                .toArray(ToolCallback[]::new);
    }

    /** Tools natifs puis outils zia-mcp du tour (un outil MCP homonyme d'un tool natif est ignoré). */
    private ToolCallback[] turnToolCallbacks(List<ToolCallback> mcpToolCallbacks) {
        if (mcpToolCallbacks.isEmpty()) {
            return toolCallbacks;
        }
        List<ToolCallback> callbacks = new ArrayList<>(List.of(toolCallbacks));
        for (ToolCallback mcpCallback : mcpToolCallbacks) {
            String name = mcpCallback.getToolDefinition().name();
            if (callbacks.stream().anyMatch(callback -> callback.getToolDefinition().name().equals(name))) {
                log.warn("Outil zia-mcp {} ignoré : un tool natif porte déjà ce nom", name);
            } else {
                callbacks.add(mcpCallback);
            }
        }
        return callbacks.toArray(ToolCallback[]::new);
    }

    /**
     * Prompt système de l'agent, suivi des règles des tools de traduction s'ils sont offerts (F7), de celles de l'envoi
     * de mails s'il est offert (F25b), de celles de l'outil des documents d'un assuré s'il est offert, puis de celles de
     * la lecture d'un document (F9e) : stable pour une configuration donnée (prefix caching).
     */
    private String agenticSystemPrompt(Question question, boolean mailTool, boolean insuredDocumentsTool,
                                       boolean documentReadingTool, Map<String, Object> toolContext) {
        // Prompt non orienté RAG : le LLM décide lui-même d'appeler le tool de recherche
        // documentaire, et répond directement aux demandes situationnelles (résumé, traduction...).
        Prompt prompt = promptRegistry.get(PromptId.AGENTIC_SYSTEM, question.language());
        ToolContextKeys.recordPrompt(toolContext, prompt);
        String system = prompt.render("response_format", question.responseFormat());
        if (translationTools) {
            Prompt translationRules = promptRegistry.get(PromptId.TRANSLATION_RULES, question.language());
            ToolContextKeys.recordPrompt(toolContext, translationRules);
            system = system.strip() + "\n\n" + translationRules.render(Map.of()).strip();
        }
        if (mailTool) {
            Prompt mailRules = promptRegistry.get(PromptId.MAIL_RULES, question.language());
            ToolContextKeys.recordPrompt(toolContext, mailRules);
            system = system.strip() + "\n\n" + mailRules.render(Map.of()).strip();
        }
        if (!insuredDocumentsTool) {
            return system;
        }
        Prompt rules = promptRegistry.get(PromptId.INSURED_DOCUMENTS_RULES, question.language());
        ToolContextKeys.recordPrompt(toolContext, rules);
        system = system.strip() + "\n\n" + rules.render(Map.of()).strip();
        if (!documentReadingTool) {
            return system;
        }
        Prompt readingRules = promptRegistry.get(PromptId.INSURED_DOCUMENT_READING_RULES, question.language());
        ToolContextKeys.recordPrompt(toolContext, readingRules);
        return system + "\n\n" + readingRules.render(Map.of()).strip();
    }

}
