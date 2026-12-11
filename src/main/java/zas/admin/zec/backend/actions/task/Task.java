package zas.admin.zec.backend.actions.task;

import tools.jackson.databind.JsonNode;

import java.time.Instant;
import java.util.UUID;

/**
 * Tâche longue d'un utilisateur (F8). {@code input} est fourni à la création par l'usage (type), {@code result} produit
 * par son {@link TaskHandler} ; {@code error} est un message destiné à l'utilisateur. {@code attempt} compte les
 * exécutions : seule la dernière peut enregistrer son issue (une exécution annulée puis relancée ne l'écrase pas).
 */
public record Task(
        UUID id,
        String userId,
        String conversationId,
        String type,
        String title,
        TaskStatus status,
        JsonNode input,
        JsonNode result,
        String error,
        int attempt,
        Instant createdAt,
        Instant startedAt,
        Instant finishedAt,
        Instant seenAt
) {
}
