package zas.admin.zec.backend.tools;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import zas.admin.zec.backend.actions.artifact.Artifact;
import zas.admin.zec.backend.actions.artifact.ArtifactException;
import zas.admin.zec.backend.actions.artifact.ArtifactService;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Tools des artefacts (F4a) : {@code create_document}, {@code read_document} et {@code edit_document}. Le document est
 * affiché dans le panneau « Artefacts » et l'utilisateur peut le modifier : l'agent le relit avant de le retoucher.
 * Les refus sont rendus à l'agent sous forme de message, balisés pour le journal des appels ({@code <error>},
 * {@code <no_document_found>}, cf. {@link ToolCallRecorder}).
 */
@Slf4j
@Component
public class ArtifactTool {

    static final String CONTEXT_MISSING = "<error>Document indisponible : contexte de conversation manquant.</error>";
    static final String NO_DOCUMENT = "<no_document_found>Aucun document dans cette conversation : utilisez "
            + "create_document pour en créer un.</no_document_found>";
    static final String UNKNOWN_DOCUMENT =
            "<no_document_found>Document « %s » introuvable dans cette conversation.</no_document_found>";
    static final String SEVERAL_DOCUMENTS =
            "<error>Plusieurs documents dans cette conversation, précisez documentId :%n%s</error>";
    static final String NOTHING_TO_EDIT = "<error>Modification impossible : fournissez edits, content ou title.</error>";
    static final String EDITS_AND_CONTENT =
            "<error>Modification impossible : fournissez edits ou content, pas les deux.</error>";

    private final ArtifactService artifactService;

    public ArtifactTool(ArtifactService artifactService) {
        this.artifactService = artifactService;
    }

    @Tool(name = "create_document", description = """
            Crée un document (courrier, note, décision, synthèse…) au format Markdown, affiché à l'utilisateur dans \
            le panneau « Artefacts » où il peut le relire, le modifier et l'exporter. À utiliser quand l'utilisateur \
            demande de rédiger un document destiné à être retravaillé ou réutilisé, pas pour une simple réponse. \
            Pour modifier un document existant, utiliser edit_document plutôt que d'en créer un nouveau. \
            Le document est autonome : pas de marqueurs de citation [n] ; citer les sources par leur titre \
            (et leur lien s'il est connu).""")
    public String createDocument(
            @ToolParam(description = "Titre court du document (ex. : « Courrier de refus de rente »).") String title,
            @ToolParam(description = "Contenu complet du document, en Markdown.") String content,
            ToolContext toolContext) {
        var context = contextMap(toolContext);
        if (!ToolCallBudget.tryAcquire(context, "create_document")) {
            return ToolCallBudget.EXHAUSTED_MESSAGE;
        }
        var scope = Scope.of(context);
        if (scope == null) {
            return CONTEXT_MISSING;
        }
        try {
            var artifact = artifactService.create(scope.userId(), scope.conversationId(), Artifact.DOCUMENT, title,
                    content);
            log.info("Document {} créé dans la conversation {}", artifact.id(), scope.conversationId());
            return ("Document « %s » créé (documentId : %s) et affiché dans le panneau « Artefacts ». Ne recopiez pas "
                    + "son contenu dans votre réponse : présentez-le brièvement.")
                    .formatted(artifact.title(), artifact.id());
        } catch (ArtifactException e) {
            return "<error>Création impossible : %s</error>".formatted(e.detail());
        }
    }

    @Tool(name = "read_document", description = """
            Lit le contenu actuel d'un document de la conversation. L'utilisateur peut l'avoir modifié : le relire \
            avant de le retoucher avec edit_document ou de répondre à une question sur son contenu.""")
    public String readDocument(
            @ToolParam(description = "Identifiant du document. Peut être null s'il n'y a qu'un document.",
                    required = false) String documentId,
            ToolContext toolContext) {
        var context = contextMap(toolContext);
        if (!ToolCallBudget.tryAcquire(context, "read_document")) {
            return ToolCallBudget.EXHAUSTED_MESSAGE;
        }
        var scope = Scope.of(context);
        if (scope == null) {
            return CONTEXT_MISSING;
        }
        var selection = select(scope, documentId);
        if (selection.id() == null) {
            return selection.message();
        }
        try {
            var artifact = artifactService.get(scope.userId(), scope.conversationId(), selection.id());
            return "Document « %s » (documentId : %s) :%n%n%s".formatted(artifact.title(), artifact.id(),
                    artifact.content());
        } catch (ArtifactException e) {
            return UNKNOWN_DOCUMENT.formatted(documentId);
        }
    }

    @Tool(name = "edit_document", description = """
            Modifie un document de la conversation. De préférence par remplacements ciblés (edits) : chaque texte \
            à remplacer (find) est recopié exactement du document et doit y être unique ; les remplacements sont \
            appliqués dans l'ordre, tous ou aucun. Pour une refonte complète, fournir plutôt le nouveau contenu \
            entier (content). Relire le document avec read_document si l'utilisateur a pu le modifier. Comme \
            pour create_document, pas de marqueurs de citation [n] : sources citées par leur titre.""")
    public String editDocument(
            @ToolParam(description = "Identifiant du document. Peut être null s'il n'y a qu'un document.",
                    required = false) String documentId,
            @ToolParam(description = "Remplacements ciblés : find (texte exact et unique) remplacé par replace.",
                    required = false) List<ArtifactService.Edit> edits,
            @ToolParam(description = "Nouveau contenu complet en Markdown, à la place de edits.", required = false)
            String content,
            @ToolParam(description = "Nouveau titre, si l'utilisateur le demande.", required = false) String title,
            ToolContext toolContext) {
        var context = contextMap(toolContext);
        if (!ToolCallBudget.tryAcquire(context, "edit_document")) {
            return ToolCallBudget.EXHAUSTED_MESSAGE;
        }
        var scope = Scope.of(context);
        if (scope == null) {
            return CONTEXT_MISSING;
        }
        boolean hasEdits = edits != null && !edits.isEmpty();
        boolean hasContent = content != null && !content.isBlank();
        if (hasEdits && hasContent) {
            return EDITS_AND_CONTENT;
        }
        if (!hasEdits && !hasContent && (title == null || title.isBlank())) {
            return NOTHING_TO_EDIT;
        }
        var selection = select(scope, documentId);
        if (selection.id() == null) {
            return selection.message();
        }
        try {
            var artifact = hasContent
                    ? artifactService.update(scope.userId(), scope.conversationId(), selection.id(), title, content)
                    : artifactService.edit(scope.userId(), scope.conversationId(), selection.id(),
                    hasEdits ? edits : List.of(), title);
            log.info("Document {} modifié dans la conversation {}", artifact.id(), scope.conversationId());
            return ("Document « %s » modifié (documentId : %s), à jour dans le panneau « Artefacts ». Ne recopiez pas "
                    + "son contenu : résumez brièvement les modifications.").formatted(artifact.title(), artifact.id());
        } catch (ArtifactException e) {
            return "<error>Modification impossible : %s</error>".formatted(e.detail());
        }
    }

    /** Document visé : celui indiqué, ou le seul de la conversation ; sinon un message pour l'agent. */
    private Selection select(Scope scope, String documentId) {
        if (documentId != null && !documentId.isBlank()) {
            try {
                return new Selection(UUID.fromString(documentId.strip()), null);
            } catch (IllegalArgumentException e) {
                return new Selection(null, UNKNOWN_DOCUMENT.formatted(documentId));
            }
        }
        var artifacts = artifactService.list(scope.userId(), scope.conversationId());
        if (artifacts.isEmpty()) {
            return new Selection(null, NO_DOCUMENT);
        }
        if (artifacts.size() == 1) {
            return new Selection(artifacts.getFirst().id(), null);
        }
        return new Selection(null, SEVERAL_DOCUMENTS.formatted(artifacts.stream()
                .map(artifact -> "- %s — %s".formatted(artifact.id(), artifact.title()))
                .collect(Collectors.joining("\n"))));
    }

    private record Selection(UUID id, String message) {}

    private record Scope(String userId, String conversationId) {

        static Scope of(Map<String, Object> context) {
            var userId = asString(context.get(ToolContextKeys.CTX_USER_ID));
            var conversationId = asString(context.get(ToolContextKeys.CTX_CONVERSATION_ID));
            return userId.isBlank() || conversationId.isBlank() ? null : new Scope(userId, conversationId);
        }
    }

    private static Map<String, Object> contextMap(ToolContext toolContext) {
        return toolContext != null ? toolContext.getContext() : Map.of();
    }

    private static String asString(Object value) {
        return value instanceof String s ? s.strip() : "";
    }
}
