package zas.admin.zec.backend.tools;

import ch.admin.zas.jweb.zia.client.TranslationClient;
import ch.admin.zas.jweb.zia.exception.ZiaException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import tools.jackson.databind.node.JsonNodeFactory;
import zas.admin.zec.backend.actions.task.TaskService;
import zas.admin.zec.backend.actions.translate.PlainTextTranslator;
import zas.admin.zec.backend.actions.translate.TranslationErrors;
import zas.admin.zec.backend.actions.translate.TranslationTaskHandler;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;
import zas.admin.zec.backend.rag.token.TranslationToken;

import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * Tools de traduction (F7) par zia-translation, avec le jeton Blue de l'utilisateur ({@link ToolContextKeys#CTX_USER_TOKEN}) :
 * {@code translate_text} (texte, avec le glossaire officiel) et {@code translate_file} (pièce jointe, en tâche de fond
 * F8). Proposés à l'agent seulement si le service est configuré ({@link #available()}).
 */
@Slf4j
@Component
public class TranslationTool {

    static final Set<String> LANGUAGES = Set.of("fr", "de", "it", "en");
    static final String UNSUPPORTED_LANGUAGE = "Langue cible « %s » non prise en charge : fr, de, it ou en.";
    static final String CONTEXT_MISSING = "Traduction impossible : contexte de conversation manquant.";
    static final String FAILED = "Traduction impossible : %s";

    private final ObjectProvider<TranslationClient> translationClient;
    private final ObjectProvider<PlainTextTranslator> plainTextTranslator;
    private final AttachmentRepository attachmentRepository;
    private final TaskService taskService;

    public TranslationTool(ObjectProvider<TranslationClient> translationClient,
                           ObjectProvider<PlainTextTranslator> plainTextTranslator,
                           AttachmentRepository attachmentRepository,
                           TaskService taskService) {
        this.translationClient = translationClient;
        this.plainTextTranslator = plainTextTranslator;
        this.attachmentRepository = attachmentRepository;
        this.taskService = taskService;
    }

    /** Vrai si zia-translation est configuré ({@code jweb.zia.translation.url}). */
    public boolean available() {
        return translationClient.getIfAvailable() != null;
    }

    @Tool(name = "translate_text", description = """
            Traduit un texte avec le service de traduction de la CdC, qui applique le glossaire officiel \
            (acronymes et termes AVS/AI). À utiliser quand l'utilisateur demande de traduire un texte, \
            un passage ou une réponse précédente. Restituez la traduction telle quelle, sans la retraduire.""")
    public String translateText(
            @ToolParam(description = "Texte à traduire, tel quel.") String text,
            @ToolParam(description = "Code de la langue cible : fr, de, it ou en.") String targetLanguage,
            ToolContext toolContext) {
        var context = contextMap(toolContext);
        if (!ToolCallBudget.tryAcquire(context, "translate_text")) {
            return ToolCallBudget.EXHAUSTED_MESSAGE;
        }
        var language = language(targetLanguage);
        if (language == null) {
            return UNSUPPORTED_LANGUAGE.formatted(targetLanguage);
        }
        if (text == null || text.isBlank()) {
            return FAILED.formatted("texte vide.");
        }
        var translator = plainTextTranslator.getIfAvailable();
        var token = asString(context.get(ToolContextKeys.CTX_USER_TOKEN));
        if (translator == null || token.isBlank()) {
            return FAILED.formatted("service de traduction indisponible.");
        }
        try {
            var translation = translator.translate(text, language, token);
            if (translation == null) {
                return FAILED.formatted("réponse vide du service de traduction.");
            }
            // Modèle, prompt et langue cible de zia-translation ; la langue cible demandée si l'ancienne version
            // du service ne les renvoie pas.
            var metadata = translation.metadata().isEmpty() ? Map.<String, Object>of("targetLanguage", language)
                    : translation.metadata();
            ToolContextKeys.emit(context, new TranslationToken(text, translation.translatedText(), metadata));
            return translation.translatedText();
        } catch (ZiaException e) {
            log.warn("Traduction d'un texte en échec : {}", e.getMessage());
            return FAILED.formatted(TranslationErrors.message(e));
        }
    }

    @Tool(name = "translate_file", description = """
            Traduit une pièce jointe de la conversation (PDF ou image) avec le service de traduction de la CdC, \
            en tâche de fond : le fichier traduit est ajouté aux pièces jointes de la conversation et \
            l'utilisateur le retrouve dans « Mes tâches ». À utiliser quand l'utilisateur demande de traduire \
            un document attaché. Si plusieurs fichiers sont attachés et que le nom n'est pas précisé, appeler \
            d'abord list_conversation_attachments.""")
    public String translateFile(
            @ToolParam(description = """
                    Nom du fichier à traduire, tel qu'il a été uploadé (ex. : « rapport.pdf »). \
                    Peut être null ou vide si un seul fichier est attaché.""", required = false)
            String filename,
            @ToolParam(description = "Code de la langue cible : fr, de, it ou en.") String targetLanguage,
            @ToolParam(description = """
                    Format du fichier traduit : « pdf » (mise en page conservée, par défaut) ou « markdown » \
                    (texte structuré, à privilégier si l'utilisateur veut retravailler le texte).""", required = false)
            String format,
            ToolContext toolContext) {
        var context = contextMap(toolContext);
        if (!ToolCallBudget.tryAcquire(context, "translate_file")) {
            return ToolCallBudget.EXHAUSTED_MESSAGE;
        }
        var language = language(targetLanguage);
        if (language == null) {
            return UNSUPPORTED_LANGUAGE.formatted(targetLanguage);
        }
        var conversationId = asString(context.get(ToolContextKeys.CTX_CONVERSATION_ID));
        var userId = asString(context.get(ToolContextKeys.CTX_USER_ID));
        var token = asString(context.get(ToolContextKeys.CTX_USER_TOKEN));
        if (conversationId.isBlank() || userId.isBlank()) {
            return CONTEXT_MISSING;
        }
        if (!available() || token.isBlank()) {
            return FAILED.formatted("service de traduction indisponible.");
        }
        var selection = AttachmentSelection.select(
                attachmentRepository.findAllByConversationIdAndUserId(conversationId, userId), filename, "translate_file");
        if (selection.attachment() == null) {
            return selection.message();
        }
        var source = selection.attachment();
        var outputFormat = TranslationTaskHandler.FORMAT_MARKDOWN.equalsIgnoreCase(asString(format))
                ? TranslationTaskHandler.FORMAT_MARKDOWN : TranslationTaskHandler.FORMAT_PDF;
        var input = JsonNodeFactory.instance.objectNode()
                .put("attachmentId", source.getId())
                .put("targetLanguage", language)
                .put("format", outputFormat);
        var task = taskService.submit(userId, conversationId, TranslationTaskHandler.TYPE,
                "Traduction de « %s » (%s)".formatted(source.getFilename(), language.toUpperCase(Locale.ROOT)), input,
                token);
        log.info("Traduction de la pièce jointe {} en {} lancée (tâche {})", source.getId(), language, task.id());
        return ("Traduction de « %s » (%s, %s) lancée en tâche de fond. Le fichier traduit sera ajouté aux pièces "
                + "jointes de la conversation et l'utilisateur le retrouvera dans « Mes tâches ». Dites-le-lui "
                + "brièvement, sans attendre le résultat ni traduire le document vous-même.")
                .formatted(source.getFilename(), language, outputFormat);
    }

    private static String language(String targetLanguage) {
        var language = asString(targetLanguage).toLowerCase(Locale.ROOT);
        return LANGUAGES.contains(language) ? language : null;
    }

    private static Map<String, Object> contextMap(ToolContext toolContext) {
        return toolContext != null ? toolContext.getContext() : Map.of();
    }

    private static String asString(Object value) {
        return value instanceof String s ? s.strip() : "";
    }
}
