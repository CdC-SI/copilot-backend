package zas.admin.zec.backend.tools;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessException;
import org.springframework.stereotype.Component;
import org.springframework.transaction.TransactionException;
import tools.jackson.databind.json.JsonMapper;
import zas.admin.zec.backend.config.properties.ToolApprovalProperties;
import zas.admin.zec.backend.persistence.repository.ToolApprovalGrantRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Approbation humaine des appels de tools (T1). Pour un tool listé dans {@code zia.tools.approval.required-tools},
 * l'appel est suspendu ({@link #await}) jusqu'à la décision de l'utilisateur ({@link #decide}), l'expiration du délai
 * ou l'arrêt de la génération ({@link #cancelAll}). Une demande n'est accessible qu'à son propriétaire
 * (utilisateur et conversation).
 *
 * <p>F9a : un tool listé dans {@code zia.tools.approval.conversation-grantable-tools} peut être autorisé pour toute la
 * conversation ({@link Verdict#APPROVE_FOR_CONVERSATION}) ; l'autorisation est persistée et ses appels suivants dans la
 * conversation ne sont plus soumis à approbation, jusqu'à la suppression de la conversation ({@link #revokeAll}).</p>
 *
 * <p>F25b : un tool listé dans {@code zia.tools.approval.editable-tools} est toujours soumis à approbation, avec son
 * propre délai ; l'utilisateur peut modifier ses arguments en l'approuvant ({@link #decide(String, String, String,
 * Verdict, Map)}), l'appel est alors exécuté avec les arguments modifiés ({@link #awaitApproval}).</p>
 *
 * <p>L'attente bloque le thread d'exécution du tool : Spring AI exécute les tools d'un flux sur
 * {@code Schedulers.boundedElastic()}.</p>
 */
@Slf4j
@Component
public class ToolApprovalService {

    /** {@code DRAFTED} (F25d) : l'utilisateur a repris le brouillon d'un tool modifiable hors de ZIA (Outlook). */
    public enum Decision { APPROVED, REJECTED, EXPIRED, CANCELLED, DRAFTED }

    /**
     * Verdict de l'utilisateur sur une demande. {@code DRAFT} (F25d) : l'appel d'un tool modifiable n'est pas exécuté,
     * l'utilisateur reprend lui-même le brouillon (arguments modifiés facultatifs, journalisés).
     */
    public enum Verdict { APPROVE, REJECT, APPROVE_FOR_CONVERSATION, DRAFT }

    /** Prise en compte d'un verdict. */
    public enum DecisionOutcome {
        RECORDED,
        /** Demande inconnue, déjà tranchée (expirée, annulée) ou d'un autre utilisateur. */
        UNKNOWN,
        /** {@link Verdict#APPROVE_FOR_CONVERSATION} pour un tool qui ne peut pas être autorisé pour la conversation. */
        NOT_GRANTABLE,
        /**
         * Arguments modifiés ou {@link Verdict#DRAFT} pour un tool non modifiable, ou arguments avec un verdict autre que
         * {@link Verdict#APPROVE} ou {@link Verdict#DRAFT}.
         */
        NOT_EDITABLE
    }

    /**
     * Demande en attente, telle qu'annoncée au frontend.
     *
     * @param conversationGrantAllowed le tool peut être autorisé pour toute la conversation
     * @param editable                 l'utilisateur peut modifier les arguments de l'appel en l'approuvant (F25b)
     */
    public record PendingApproval(String approvalId, Instant expiresAt, boolean conversationGrantAllowed,
                                  boolean editable) {}

    /**
     * Issue d'une demande.
     *
     * @param arguments arguments modifiés par l'utilisateur (JSON) ; {@code null} : arguments du LLM inchangés
     */
    public record Approval(Decision decision, String arguments) {}

    private record Pending(String userId, String conversationId, String tool, Instant expiresAt,
                           CompletableFuture<Approval> decision) {
        boolean belongsTo(String userId, String conversationId) {
            return Objects.equals(this.userId, userId) && Objects.equals(this.conversationId, conversationId);
        }
    }

    private static final JsonMapper JSON = JsonMapper.builder().build();

    private final Set<String> requiredTools;
    private final Set<String> conversationGrantableTools;
    private final Set<String> editableTools;
    private final Duration timeout;
    private final Duration editableTimeout;
    private final ToolApprovalGrantRepository grants;
    private final Map<String, Pending> pending = new ConcurrentHashMap<>();

    /** Sans persistance : aucune autorisation pour la conversation. */
    public ToolApprovalService(ToolApprovalProperties properties) {
        this(properties, null);
    }

    @Autowired
    public ToolApprovalService(ToolApprovalProperties properties, ToolApprovalGrantRepository grants) {
        this.editableTools = Set.copyOf(properties.editableTools());
        this.requiredTools = Stream.concat(properties.requiredTools().stream(), editableTools.stream())
                .collect(Collectors.toUnmodifiableSet());
        this.grants = grants;
        this.conversationGrantableTools = grants == null ? Set.of()
                : properties.conversationGrantableTools().stream()
                .filter(tool -> requiredTools.contains(tool) && !editableTools.contains(tool))
                .collect(Collectors.toUnmodifiableSet());
        this.timeout = properties.timeout();
        this.editableTimeout = properties.editableTimeout();
        if (!requiredTools.isEmpty()) {
            log.info("Approbation requise pour les tools {} (délai {}), autorisables pour une conversation : {}, "
                    + "modifiables : {} (délai {})", requiredTools, timeout, conversationGrantableTools, editableTools,
                    editableTimeout);
        }
    }

    public boolean requiresApproval(String tool) {
        return requiredTools.contains(tool);
    }

    /** L'utilisateur peut modifier les arguments d'un appel du tool en l'approuvant (F25b). */
    public boolean isEditable(String tool) {
        return tool != null && editableTools.contains(tool);
    }

    /**
     * Un appel du tool dans cette conversation doit-il être approuvé : tool soumis à approbation et non autorisé pour
     * la conversation. Si l'autorisation ne peut pas être lue, l'approbation est demandée.
     */
    public boolean requiresApproval(String tool, String userId, String conversationId) {
        return requiresApproval(tool) && !isGrantedForConversation(tool, userId, conversationId);
    }

    public boolean canBeGrantedForConversation(String tool) {
        return tool != null && conversationGrantableTools.contains(tool);
    }

    private boolean isGrantedForConversation(String tool, String userId, String conversationId) {
        if (!canBeGrantedForConversation(tool) || userId == null || conversationId == null) {
            return false;
        }
        try {
            return grants.exists(userId, conversationId, tool);
        } catch (DataAccessException e) {
            log.warn("Lecture de l'autorisation du tool {} pour la conversation impossible ({}) : approbation demandée",
                    tool, e.getClass().getSimpleName());
            return false;
        }
    }

    /** Ouvre une demande d'approbation ; la décision est attendue par {@link #await}. */
    public PendingApproval open(String userId, String conversationId) {
        return open(userId, conversationId, null);
    }

    /**
     * Ouvre une demande d'approbation pour un appel du tool ; la décision est attendue par {@link #awaitApproval}. Un
     * tool modifiable a son propre délai.
     */
    public PendingApproval open(String userId, String conversationId, String tool) {
        String approvalId = UUID.randomUUID().toString();
        boolean editable = isEditable(tool);
        Instant expiresAt = Instant.now().plus(editable ? editableTimeout : timeout);
        pending.put(approvalId, new Pending(userId, conversationId, tool, expiresAt, new CompletableFuture<>()));
        return new PendingApproval(approvalId, expiresAt,
                userId != null && conversationId != null && canBeGrantedForConversation(tool), editable);
    }

    /** Décision seule : voir {@link #awaitApproval}. */
    public Decision await(String approvalId) {
        return awaitApproval(approvalId).decision();
    }

    /**
     * Attend la décision (bloquant), au plus le délai de la demande. Le premier verdict l'emporte : une décision arrivée
     * après l'expiration est ignorée. La demande est retirée dans tous les cas.
     */
    public Approval awaitApproval(String approvalId) {
        Pending request = pending.get(approvalId);
        if (request == null) {
            return new Approval(Decision.CANCELLED, null);
        }
        try {
            long remainingMillis = Duration.between(Instant.now(), request.expiresAt()).toMillis();
            if (remainingMillis <= 0) {
                complete(request, Decision.EXPIRED);
                return request.decision().join();
            }
            return request.decision().get(remainingMillis, TimeUnit.MILLISECONDS);
        } catch (TimeoutException e) {
            complete(request, Decision.EXPIRED);
            return request.decision().join();
        } catch (InterruptedException e) {
            Thread.currentThread().interrupt();
            complete(request, Decision.CANCELLED);
            return request.decision().join();
        } catch (ExecutionException e) {
            return new Approval(Decision.CANCELLED, null);
        } finally {
            pending.remove(approvalId);
        }
    }

    /**
     * Enregistre la décision de l'utilisateur.
     *
     * @return {@code false} si la demande est inconnue, déjà tranchée (expirée, annulée) ou d'un autre utilisateur
     */
    public boolean decide(String userId, String conversationId, String approvalId, boolean approved) {
        return decide(userId, conversationId, approvalId, approved ? Verdict.APPROVE : Verdict.REJECT)
                == DecisionOutcome.RECORDED;
    }

    /**
     * Enregistre le verdict de l'utilisateur. {@link Verdict#APPROVE_FOR_CONVERSATION} approuve l'appel et persiste
     * l'autorisation (validée hors transaction) avant de libérer l'appel, pour que les appels suivants du tour n'aient
     * plus à être approuvés ; si elle ne peut pas être persistée, l'appel reste approuvé et les suivants seront soumis
     * à approbation. La persistance et la décision se font sous le verrou de la demande, que prennent aussi
     * l'expiration et l'annulation : une autorisation n'est enregistrée que pour un verdict accepté.
     */
    public DecisionOutcome decide(String userId, String conversationId, String approvalId, Verdict verdict) {
        return decide(userId, conversationId, approvalId, verdict, null);
    }

    /**
     * Enregistre le verdict de l'utilisateur, avec les arguments qu'il a modifiés (F25b) : acceptés seulement pour
     * approuver ({@link Verdict#APPROVE}) l'appel d'un tool modifiable, ils remplacent alors ceux du LLM.
     *
     * @param arguments arguments modifiés ; {@code null} : arguments du LLM inchangés
     * @see #decide(String, String, String, Verdict)
     */
    public DecisionOutcome decide(String userId, String conversationId, String approvalId, Verdict verdict,
                                  Map<String, Object> arguments) {
        Pending request = pending.get(approvalId);
        if (request == null || !request.belongsTo(userId, conversationId)) {
            return DecisionOutcome.UNKNOWN;
        }
        if (verdict == Verdict.APPROVE_FOR_CONVERSATION
                && (userId == null || conversationId == null || !canBeGrantedForConversation(request.tool()))) {
            return DecisionOutcome.NOT_GRANTABLE;
        }
        boolean editing = arguments != null || verdict == Verdict.DRAFT;
        if (editing && (verdict == Verdict.REJECT || verdict == Verdict.APPROVE_FOR_CONVERSATION
                || !isEditable(request.tool()))) {
            return DecisionOutcome.NOT_EDITABLE;
        }
        // F25d : le brouillon (fichier .eml pour Outlook) n'a de sens que pour un mail.
        if (verdict == Verdict.DRAFT && !MailTool.NAME.equals(request.tool())) {
            return DecisionOutcome.NOT_EDITABLE;
        }
        String editedArguments = arguments == null ? null : JSON.writeValueAsString(arguments);
        synchronized (request) {
            if (Instant.now().compareTo(request.expiresAt()) >= 0) {
                request.decision().complete(new Approval(Decision.EXPIRED, null));
                return DecisionOutcome.UNKNOWN;
            }
            if (request.decision().isDone()) {
                return DecisionOutcome.UNKNOWN;
            }
            if (verdict == Verdict.APPROVE_FOR_CONVERSATION) {
                grant(userId, conversationId, request.tool());
            }
            var approval = switch (verdict) {
                case REJECT -> new Approval(Decision.REJECTED, null);
                case DRAFT -> new Approval(Decision.DRAFTED, editedArguments);
                case APPROVE, APPROVE_FOR_CONVERSATION -> new Approval(Decision.APPROVED, editedArguments);
            };
            return request.decision().complete(approval) ? DecisionOutcome.RECORDED : DecisionOutcome.UNKNOWN;
        }
    }

    private void grant(String userId, String conversationId, String tool) {
        try {
            grants.grant(userId, conversationId, tool, Instant.now());
            log.info("Tool {} autorisé pour la conversation", tool);
        } catch (DataAccessException | TransactionException e) {
            log.warn("Autorisation du tool {} pour la conversation non enregistrée ({})", tool,
                    e.getClass().getSimpleName());
        }
    }

    /**
     * Suppression de la conversation : ses demandes en attente sont annulées (après la fin d'un verdict en cours
     * d'enregistrement), puis ses autorisations retirées ; un verdict ultérieur sur ces demandes est sans effet.
     */
    public void revokeAll(String userId, String conversationId) {
        cancelAll(userId, conversationId);
        if (grants != null) {
            grants.deleteAll(userId, conversationId);
        }
    }

    /** Arrêt de la génération (Stop, déconnexion) : les demandes en attente de la conversation sont annulées. */
    public void cancelAll(String userId, String conversationId) {
        pending.values().stream()
                .filter(request -> request.belongsTo(userId, conversationId))
                .forEach(request -> complete(request, Decision.CANCELLED));
    }

    /** Transition sous le verrou de la demande : attend la fin d'un verdict en cours d'enregistrement ({@link #decide}). */
    private static void complete(Pending request, Decision decision) {
        synchronized (request) {
            request.decision().complete(new Approval(decision, null));
        }
    }
}
