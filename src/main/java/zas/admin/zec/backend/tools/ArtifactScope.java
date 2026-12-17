package zas.admin.zec.backend.tools;

import zas.admin.zec.backend.actions.artifact.ArtifactService;

import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Conversation et artefact visés par un outil des artefacts (F4a, F24a) : l'artefact indiqué ou le seul de son type
 * dans la conversation. Un identifiant d'un autre type est traité comme inconnu.
 */
record ArtifactScope(String userId, String conversationId) {

    /** Messages pour l'agent : aucun artefact, identifiant inconnu ({@code %s}), plusieurs artefacts ({@code %s}). */
    record Messages(String none, String unknown, String several) {}

    record Selection(UUID id, String message) {}

    /** Portée tirée du contexte de l'outil, ou {@code null} si l'utilisateur ou la conversation manque. */
    static ArtifactScope of(Map<String, Object> context) {
        var userId = asString(context.get(ToolContextKeys.CTX_USER_ID));
        var conversationId = asString(context.get(ToolContextKeys.CTX_CONVERSATION_ID));
        return userId.isBlank() || conversationId.isBlank() ? null : new ArtifactScope(userId, conversationId);
    }

    Selection select(ArtifactService service, String type, String artifactId, Messages messages) {
        var artifacts = service.list(userId, conversationId).stream()
                .filter(artifact -> type.equals(artifact.type()))
                .toList();
        if (artifactId != null && !artifactId.isBlank()) {
            var id = artifactId.strip();
            return artifacts.stream()
                    .filter(artifact -> artifact.id().toString().equalsIgnoreCase(id))
                    .findFirst()
                    .map(artifact -> new Selection(artifact.id(), null))
                    .orElseGet(() -> new Selection(null, messages.unknown().formatted(artifactId)));
        }
        if (artifacts.isEmpty()) {
            return new Selection(null, messages.none());
        }
        if (artifacts.size() == 1) {
            return new Selection(artifacts.getFirst().id(), null);
        }
        return new Selection(null, messages.several().formatted(artifacts.stream()
                .map(artifact -> "- %s — %s".formatted(artifact.id(), artifact.title()))
                .collect(Collectors.joining("\n"))));
    }

    private static String asString(Object value) {
        return value instanceof String s ? s.strip() : "";
    }
}
