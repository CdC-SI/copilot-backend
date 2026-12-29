package zas.admin.zec.backend.actions.converse;

import zas.admin.zec.backend.tools.ToolApprovalService.Verdict;

import java.util.Map;

/**
 * T1 : corps de la décision sur un appel de tool soumis à approbation. F25b : {@code arguments} (facultatif) remplace
 * les arguments du LLM, seulement pour approuver ({@code APPROVE}) l'appel d'un tool modifiable. F25d : {@code DRAFT}
 * clôt l'appel d'un tool modifiable sans l'exécuter (brouillon ouvert dans Outlook), avec ses arguments facultatifs.
 */
public record ToolApprovalDecision(Decision decision, Map<String, Object> arguments) {

    /** Décision sans modification des arguments. */
    public ToolApprovalDecision(Decision decision) {
        this(decision, null);
    }

    /** {@code APPROVE_FOR_CONVERSATION} (F9a) : approuve l'appel et les suivants du même tool dans la conversation. */
    public enum Decision {
        APPROVE(Verdict.APPROVE), REJECT(Verdict.REJECT), APPROVE_FOR_CONVERSATION(Verdict.APPROVE_FOR_CONVERSATION),
        DRAFT(Verdict.DRAFT);

        private final Verdict verdict;

        Decision(Verdict verdict) {
            this.verdict = verdict;
        }

        public Verdict verdict() {
            return verdict;
        }
    }
}
