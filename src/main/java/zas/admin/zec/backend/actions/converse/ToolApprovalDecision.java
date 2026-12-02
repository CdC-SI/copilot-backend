package zas.admin.zec.backend.actions.converse;

import zas.admin.zec.backend.tools.ToolApprovalService.Verdict;

/** T1 : corps de la décision sur un appel de tool soumis à approbation. */
public record ToolApprovalDecision(Decision decision) {

    /** {@code APPROVE_FOR_CONVERSATION} (F9a) : approuve l'appel et les suivants du même tool dans la conversation. */
    public enum Decision {
        APPROVE(Verdict.APPROVE), REJECT(Verdict.REJECT), APPROVE_FOR_CONVERSATION(Verdict.APPROVE_FOR_CONVERSATION);

        private final Verdict verdict;

        Decision(Verdict verdict) {
            this.verdict = verdict;
        }

        public Verdict verdict() {
            return verdict;
        }
    }
}
