package zas.admin.zec.backend.tools;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import zas.admin.zec.backend.actions.artifact.Artifact;
import zas.admin.zec.backend.actions.artifact.ArtifactException;
import zas.admin.zec.backend.actions.artifact.ArtifactService;
import zas.admin.zec.backend.actions.artifact.Presentation;

import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * Tools des présentations (F24a) : {@code create_presentation}, {@code read_presentation} et
 * {@code edit_presentation}. L'agent rédige le plan des diapositives ; le serveur le met en forme dans le modèle
 * PowerPoint officiel (aperçu et export PPTX depuis le panneau « Artefacts »). Mêmes conventions que
 * {@link ArtifactTool} pour les refus.
 */
@Slf4j
@Component
public class PresentationTool {

    static final String CONTEXT_MISSING =
            "<error>Présentation indisponible : contexte de conversation manquant.</error>";
    static final String NO_PRESENTATION = "<no_document_found>Aucune présentation dans cette conversation : utilisez "
            + "create_presentation pour en créer une.</no_document_found>";
    static final String UNKNOWN_PRESENTATION =
            "<no_document_found>Présentation « %s » introuvable dans cette conversation.</no_document_found>";
    static final String SEVERAL_PRESENTATIONS =
            "<error>Plusieurs présentations dans cette conversation, précisez presentationId :%n%s</error>";
    static final String NOTHING_TO_EDIT =
            "<error>Modification impossible : fournissez slides, replacements ou title.</error>";
    static final String SLIDES_AND_REPLACEMENTS =
            "<error>Modification impossible : fournissez slides ou replacements, pas les deux.</error>";
    private static final ArtifactScope.Messages MESSAGES =
            new ArtifactScope.Messages(NO_PRESENTATION, UNKNOWN_PRESENTATION, SEVERAL_PRESENTATIONS);
    private static final String SLIDES_DESCRIPTION = """
            Diapositives, dans l'ordre. layout : « title » (diapositive de titre : title et subtitle facultatif, \
            la date par défaut), « content » (title et bullets) ou « two_columns » (title, bullets et secondColumn, \
            pour comparer). Puces courtes, 6 au plus par colonne ; une sous-puce est précédée de deux espaces par \
            niveau (deux niveaux au plus). notes : notes de l'orateur, facultatives.""";

    /** Remplacement de la diapositive {@code number} (à partir de 1). */
    public record SlideReplacement(int number, Presentation.Slide slide) {}

    private final ArtifactService artifactService;

    public PresentationTool(ArtifactService artifactService) {
        this.artifactService = artifactService;
    }

    @Tool(name = "create_presentation", description = """
            Crée une présentation PowerPoint dans le modèle officiel de la CdC, affichée à l'utilisateur dans le \
            panneau « Artefacts » où il peut la parcourir et la télécharger (PPTX). À utiliser quand l'utilisateur \
            demande des diapositives ou une présentation. Vous rédigez le plan (titres, puces, notes) : la mise en \
            forme est automatique. Commencer par une diapositive de titre ; une idée par diapositive. Pour modifier \
            une présentation existante, utiliser edit_presentation. Pour tirer une présentation d'un document \
            (conversion), lire le document avec read_document puis créer la présentation avec cet outil : le \
            document est conservé. Pas de marqueurs de citation [n] : sources citées \
            par leur titre, dans une diapositive ou dans les notes.""")
    public String createPresentation(
            @ToolParam(description = "Titre de la présentation, repris dans le pied de page des diapositives.")
            String title,
            @ToolParam(description = SLIDES_DESCRIPTION) List<Presentation.Slide> slides,
            ToolContext toolContext) {
        var context = contextMap(toolContext);
        if (!ToolCallBudget.tryAcquire(context, "create_presentation")) {
            return ToolCallBudget.EXHAUSTED_MESSAGE;
        }
        var scope = ArtifactScope.of(context);
        if (scope == null) {
            return CONTEXT_MISSING;
        }
        try {
            var artifact = artifactService.create(scope.userId(), scope.conversationId(), Artifact.PRESENTATION,
                    title, new Presentation(slides).toJson());
            log.info("Présentation {} créée dans la conversation {}", artifact.id(), scope.conversationId());
            return ("Présentation « %s » créée (presentationId : %s, %d diapositives) et affichée dans le panneau "
                    + "« Artefacts ». Ne recopiez pas son contenu dans votre réponse : présentez-la brièvement.")
                    .formatted(artifact.title(), artifact.id(), slides.size());
        } catch (ArtifactException e) {
            return "<error>Création impossible : %s</error>".formatted(e.detail());
        }
    }

    @Tool(name = "read_presentation", description = """
            Lit le plan actuel d'une présentation de la conversation (diapositives numérotées à partir de 1). \
            L'utilisateur peut l'avoir modifiée : la relire avant de la retoucher avec edit_presentation.""")
    public String readPresentation(
            @ToolParam(description = "Identifiant de la présentation. Peut être null s'il n'y en a qu'une.",
                    required = false) String presentationId,
            ToolContext toolContext) {
        var context = contextMap(toolContext);
        if (!ToolCallBudget.tryAcquire(context, "read_presentation")) {
            return ToolCallBudget.EXHAUSTED_MESSAGE;
        }
        var scope = ArtifactScope.of(context);
        if (scope == null) {
            return CONTEXT_MISSING;
        }
        var selection = scope.select(artifactService, Artifact.PRESENTATION, presentationId, MESSAGES);
        if (selection.id() == null) {
            return selection.message();
        }
        try {
            var artifact = artifactService.get(scope.userId(), scope.conversationId(), selection.id());
            return "Présentation « %s » (presentationId : %s) :%n%n%s".formatted(artifact.title(), artifact.id(),
                    artifact.content());
        } catch (ArtifactException e) {
            return UNKNOWN_PRESENTATION.formatted(presentationId);
        }
    }

    @Tool(name = "edit_presentation", description = """
            Modifie une présentation de la conversation : remplacer certaines diapositives (replacements, par \
            numéro à partir de 1) ou, pour ajouter, retirer ou réordonner des diapositives, fournir la liste \
            complète (slides). Relire la présentation avec read_presentation si l'utilisateur a pu la modifier.""")
    public String editPresentation(
            @ToolParam(description = "Identifiant de la présentation. Peut être null s'il n'y en a qu'une.",
                    required = false) String presentationId,
            @ToolParam(description = "Liste complète des diapositives, à la place de replacements. "
                    + SLIDES_DESCRIPTION, required = false) List<Presentation.Slide> slides,
            @ToolParam(description = "Diapositives à remplacer : number (à partir de 1) et slide (même format que "
                    + "slides).", required = false) List<SlideReplacement> replacements,
            @ToolParam(description = "Nouveau titre, si l'utilisateur le demande.", required = false) String title,
            ToolContext toolContext) {
        var context = contextMap(toolContext);
        if (!ToolCallBudget.tryAcquire(context, "edit_presentation")) {
            return ToolCallBudget.EXHAUSTED_MESSAGE;
        }
        var scope = ArtifactScope.of(context);
        if (scope == null) {
            return CONTEXT_MISSING;
        }
        boolean hasSlides = slides != null && !slides.isEmpty();
        boolean hasReplacements = replacements != null && !replacements.isEmpty();
        if (hasSlides && hasReplacements) {
            return SLIDES_AND_REPLACEMENTS;
        }
        if (!hasSlides && !hasReplacements && (title == null || title.isBlank())) {
            return NOTHING_TO_EDIT;
        }
        var selection = scope.select(artifactService, Artifact.PRESENTATION, presentationId, MESSAGES);
        if (selection.id() == null) {
            return selection.message();
        }
        try {
            var artifact = hasSlides
                    ? artifactService.update(scope.userId(), scope.conversationId(), selection.id(), title,
                    new Presentation(slides).toJson())
                    : artifactService.replaceSlides(scope.userId(), scope.conversationId(), selection.id(),
                    hasReplacements ? byNumber(replacements) : Map.of(), title);
            log.info("Présentation {} modifiée dans la conversation {}", artifact.id(), scope.conversationId());
            return ("Présentation « %s » modifiée (presentationId : %s), à jour dans le panneau « Artefacts ». Ne "
                    + "recopiez pas son contenu : résumez brièvement les modifications.")
                    .formatted(artifact.title(), artifact.id());
        } catch (ArtifactException e) {
            return "<error>Modification impossible : %s</error>".formatted(e.detail());
        }
    }

    private static Map<Integer, Presentation.Slide> byNumber(List<SlideReplacement> replacements) {
        var slides = new LinkedHashMap<Integer, Presentation.Slide>();
        for (var replacement : replacements) {
            if (replacement != null) {
                slides.put(replacement.number(), replacement.slide());
            }
        }
        return slides;
    }

    private static Map<String, Object> contextMap(ToolContext toolContext) {
        return toolContext != null ? toolContext.getContext() : Map.of();
    }
}
