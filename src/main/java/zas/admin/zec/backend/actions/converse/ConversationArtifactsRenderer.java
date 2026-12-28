package zas.admin.zec.backend.actions.converse;

import zas.admin.zec.backend.actions.artifact.Artifact;

import java.util.List;

/**
 * Bloc {@code <conversation_artifacts>} préfixé à la question courante (F28) : documents et présentations de la
 * conversation (type, identifiant, titre, sans contenu), du plus ancien au plus récent. L'historique ne garde pas les
 * appels d'outils : sans ce bloc, l'agent ignore ce qui existe et peut annoncer une création sans appeler l'outil.
 *
 * <p>Rendu uniquement sur la question courante, comme {@link ConversationAttachmentsRenderer} (prefix caching).</p>
 */
final class ConversationArtifactsRenderer {

    private ConversationArtifactsRenderer() {}

    static String render(List<Artifact> artifacts) {
        if (artifacts == null || artifacts.isEmpty()) {
            return "";
        }
        var sb = new StringBuilder("<conversation_artifacts>\n");
        for (Artifact artifact : artifacts) {
            sb.append("- type=").append(artifact.type()).append("; id=").append(artifact.id())
                    .append("; title=\"").append(clean(artifact.title())).append("\"\n");
        }
        return sb.append("</conversation_artifacts>").toString();
    }

    private static String clean(String title) {
        return title == null ? "" : title.replace('"', '\'').replace('\n', ' ').strip();
    }
}
