package zas.admin.zec.backend.tools;

import org.springframework.ai.document.Document;
import reactor.core.publisher.Sinks;
import zas.admin.zec.backend.prompts.Prompt;
import zas.admin.zec.backend.rag.ChatStatus;
import zas.admin.zec.backend.rag.CitationRefs;
import zas.admin.zec.backend.rag.token.StatusToken;
import zas.admin.zec.backend.rag.token.Token;

import java.util.Collection;
import java.util.Map;

/**
 * Constantes de clés partagées entre tous les tools Spring AI et leurs appelants pour alimenter
 * le {@link org.springframework.ai.chat.model.ToolContext}.
 *
 * <p>Deux familles de clés :</p>
 * <ul>
 *   <li><b>CTX_*</b> — données contextuelles non fournies par le LLM (identité, langue, workspace…)</li>
 *   <li><b>Sinks</b> — canaux réactifs partagés pour remonter des informations au flux principal
 *       pendant l'exécution des tools :
 *       <ul>
 *         <li>{@link #CTX_RETRIEVED_DOCUMENTS} : collection de {@link Document} pour reconstruire
 *             les sources.</li>
 *         <li>{@link #CTX_STATUS_SINK} : sink de {@link Token} pour émettre des
 *             {@link StatusToken} en temps réel avant/pendant le traitement d'un tool.</li>
 *       </ul>
 *   </li>
 * </ul>
 */
public final class ToolContextKeys {

    /** Identifiant de l'utilisateur courant — non fourni par le LLM. */
    public static final String CTX_USER_ID = "userId";

    /** Code de langue de l'interface (fr / de / it) — non fourni par le LLM. */
    public static final String CTX_LANGUAGE = "language";

    /** Workspace courant — non fourni par le LLM. */
    public static final String CTX_WORKSPACE = "workspace";

    /** Identifiant de la conversation courante — non fourni par le LLM. */
    public static final String CTX_CONVERSATION_ID = "conversationId";

    /**
     * Question originale de l'utilisateur (telle que saisie), non fournie par le LLM. Contrairement
     * à la requête de recherche reformulée par le LLM, elle est stable entre une inférence de
     * workspace et une éventuelle relance corrigée de la même question ; elle sert donc de clé de
     * matching pour le monitoring de l'inférence de workspace
     * ({@link WorkspaceInferenceMonitoringService}).
     */
    public static final String CTX_ORIGINAL_QUESTION = "originalQuestion";

    /**
     * Clé d'une {@link Collection} mutable de {@link Document} fournie par l'appelant.
     * Les tools y déposent les documents récupérés afin que l'appelant puisse reconstruire
     * les {@link zas.admin.zec.backend.rag.token.SourceToken} une fois la génération terminée.
     */
    public static final String CTX_RETRIEVED_DOCUMENTS = "retrievedDocuments";

    /**
     * Clé d'un {@link java.util.concurrent.atomic.AtomicReference}{@code <}{@link String}{@code >}
     * fourni par l'appelant. {@link zas.admin.zec.backend.tools.RAGTool} y dépose le nom du
     * workspace effectivement utilisé (connu dès le départ, ou inféré s'il était absent du
     * contexte), afin que l'appelant puisse reconstruire un
     * {@link zas.admin.zec.backend.rag.token.WorkspaceToken} une fois la génération terminée.
     */
    public static final String CTX_RESOLVED_WORKSPACE = "resolvedWorkspace";

    /**
     * Clé d'un {@link Sinks.Many}{@code <}{@link Token}{@code >} fourni par l'appelant.
     * Les tools y émettent des {@link StatusToken} <em>avant</em> leur traitement afin de
     * notifier le frontend en temps réel (retrieval, OCR, tool-calling…) via le flux SSE.
     *
     * <p>L'appelant est responsable de compléter le sink ({@link Sinks.Many#tryEmitComplete()})
     * une fois le flux de texte terminé.</p>
     */
    public static final String CTX_STATUS_SINK = "statusSink";

    /**
     * Clé d'un {@link java.util.concurrent.atomic.AtomicInteger} fourni par l'appelant : nombre
     * d'appels de tools encore autorisés pendant le tour courant (tous tools confondus).
     * Cf. {@link ToolCallBudget}.
     */
    public static final String CTX_TOOL_CALL_BUDGET = "toolCallBudget";

    /**
     * Clé d'une liste thread-safe de {@link zas.admin.zec.backend.rag.TurnUsage.LlmCall} fournie par l'appelant :
     * les tools y déposent l'usage des appels LLM qu'ils font eux-mêmes (ex. inférence du workspace).
     */
    public static final String CTX_LLM_USAGE = "llmUsage";

    /**
     * Clé d'une {@link Map} thread-safe ({@code <clé>/<langue>} → version) fournie par l'appelant : les tools y
     * déposent les versions des prompts qu'ils utilisent, tracées avec le tour (cf.
     * {@link #recordPrompt(Map, Prompt)}).
     */
    public static final String CTX_PROMPT_VERSIONS = "promptVersions";

    /**
     * Jeton Blue de l'utilisateur ({@code Bearer <jwt>}), transmis aux services internes appelés en son nom
     * (zia-rag, T2) — non fourni par le LLM. Absent hors authentification JWT.
     */
    public static final String CTX_USER_TOKEN = "userToken";

    /**
     * Clé d'un {@link CitationRefs} fourni par l'appelant : références courtes ({@code ref}) des extraits lus pendant le
     * tour, que l'agent cite {@code [n]} (cf. {@link #citationRef(Map, String)}).
     */
    public static final String CTX_CITATION_REFS = "citationRefs";

    private ToolContextKeys() {
        // Classe utilitaire — pas d'instanciation.
    }

    /** Référence de citation de l'extrait {@code id}, ou {@code null} si l'appelant ne gère pas les citations. */
    public static Integer citationRef(Map<String, Object> context, String id) {
        return id != null && context.get(CTX_CITATION_REFS) instanceof CitationRefs refs ? refs.refFor(id) : null;
    }

    /** Dépose la version d'un prompt dans {@link #CTX_PROMPT_VERSIONS}, si l'appelant l'a fourni. */
    @SuppressWarnings("unchecked")
    public static void recordPrompt(Map<String, Object> context, Prompt prompt) {
        if (context.get(CTX_PROMPT_VERSIONS) instanceof Map<?, ?> versions) {
            ((Map<String, String>) versions).put(prompt.traceKey(), prompt.version());
        }
    }

    /**
     * Émet un {@link StatusToken} dans le sink de statut du contexte, si présent.
     *
     * <p>Sans effet si {@link #CTX_STATUS_SINK} est absent, ou si le sink est déjà terminé
     * ({@link Sinks.EmitResult} non propagée).</p>
     *
     * @param context contexte du tool ({@link org.springframework.ai.chat.model.ToolContext#getContext()})
     * @param status  statut à émettre
     * @param lang    code langue (fr / de / it) pour le message localisé
     * @param args    arguments optionnels de formatage (ex. nom du tool pour {@link ChatStatus#TOOL_USE})
     */
    public static void emitStatus(Map<String, Object> context, ChatStatus status, String lang, Object... args) {
        emit(context, new StatusToken(status, lang, args));
    }

    /** Émet un {@link Token} dans le sink de statut du contexte, si présent (mêmes règles que {@link #emitStatus}). */
    @SuppressWarnings("unchecked")
    public static void emit(Map<String, Object> context, Token token) {
        if (context.get(CTX_STATUS_SINK) instanceof Sinks.Many<?> rawSink) {
            ((Sinks.Many<Token>) rawSink).tryEmitNext(token);
        }
    }
}

