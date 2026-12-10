package zas.admin.zec.backend.actions.converse;

import jakarta.annotation.Nullable;

/**
 * Réponse encore produite sur une conversation (T6), pas encore enregistrée : le client affiche la question et
 * reprend le flux ({@code GET /api/conversations/{conversationId}/generations/{messageId}/events}).
 *
 * @param messageId        identifiant de la réponse produite
 * @param query            question posée
 * @param replaceMessageId réponse remplacée (régénération, édition), encore présente dans l'historique
 */
public record ActiveGeneration(String messageId, String query, @Nullable String replaceMessageId) {
}
