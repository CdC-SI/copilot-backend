package zas.admin.zec.backend.actions.translate;

import ch.admin.zas.jweb.zia.client.TranslationClient;
import ch.admin.zas.jweb.zia.exception.ZiaException;
import ch.admin.zas.jweb.zia.model.translation.OutputFormat;
import ch.admin.zas.jweb.zia.model.translation.TranslatedDocument;
import ch.admin.zas.jweb.zia.model.translation.TranslationRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.node.JsonNodeFactory;
import zas.admin.zec.backend.actions.converse.AttachmentStatus;
import zas.admin.zec.backend.actions.converse.AttachmentUploadedEvent;
import zas.admin.zec.backend.actions.task.Task;
import zas.admin.zec.backend.actions.task.TaskFailedException;
import zas.admin.zec.backend.actions.task.TaskHandler;
import zas.admin.zec.backend.config.properties.AttachmentOcrProperties;
import zas.admin.zec.backend.persistence.entity.AttachmentEntity;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;

import java.time.LocalDateTime;
import java.util.Locale;

/**
 * Traduction d'une pièce jointe (F7), en tâche de fond : la pièce jointe {@code attachmentId} de la conversation de la
 * tâche est traduite par zia-translation en {@code targetLanguage}, au format {@code format} ({@code pdf} ou
 * {@code markdown}), avec le jeton Blue de l'utilisateur. Le fichier traduit est ajouté aux pièces jointes de la
 * conversation (téléchargeable et lisible par l'agent) : un Markdown est aussitôt exploitable, le texte d'un PDF est
 * extrait comme pour un upload.
 */
@Slf4j
@Component
public class TranslationTaskHandler implements TaskHandler {

    public static final String TYPE = "translation";
    public static final String FORMAT_PDF = "pdf";
    public static final String FORMAT_MARKDOWN = "markdown";

    static final String UNAVAILABLE = "Le service de traduction n'est pas configuré.";
    static final String TOKEN_MISSING = "Traduction interrompue (redémarrage du service) : relancez-la.";
    static final String SOURCE_MISSING = "Le fichier à traduire n'existe plus.";
    static final int FILENAME_MAX_LENGTH = 255;

    private final ObjectProvider<TranslationClient> translationClient;
    private final AttachmentRepository attachmentRepository;
    private final TransactionTemplate transactionTemplate;
    private final ApplicationEventPublisher eventPublisher;
    private final AttachmentOcrProperties attachmentOcrProperties;

    public TranslationTaskHandler(ObjectProvider<TranslationClient> translationClient,
                                  AttachmentRepository attachmentRepository,
                                  TransactionTemplate transactionTemplate,
                                  ApplicationEventPublisher eventPublisher,
                                  AttachmentOcrProperties attachmentOcrProperties) {
        this.translationClient = translationClient;
        this.attachmentRepository = attachmentRepository;
        this.transactionTemplate = transactionTemplate;
        this.eventPublisher = eventPublisher;
        this.attachmentOcrProperties = attachmentOcrProperties;
    }

    @Override
    public String type() {
        return TYPE;
    }

    @Override
    public JsonNode run(Task task, String userToken) {
        var client = translationClient.getIfAvailable();
        if (client == null) {
            throw new TaskFailedException(UNAVAILABLE);
        }
        if (userToken == null) {
            throw new TaskFailedException(TOKEN_MISSING);
        }
        var input = task.input();
        var language = input.path("targetLanguage").asString();
        var format = FORMAT_MARKDOWN.equals(input.path("format").asString()) ? OutputFormat.MARKDOWN : OutputFormat.PDF;
        var source = attachmentRepository.findByIdAndConversationIdAndUserId(input.path("attachmentId").asLong(),
                        task.conversationId(), task.userId())
                .orElseThrow(() -> new TaskFailedException(SOURCE_MISSING));

        TranslatedDocument document;
        try {
            document = client.translateAsync(format,
                    TranslationRequest.of(source.getFileBytes(), source.getFilename(), language), userToken).block();
        } catch (ZiaException e) {
            log.warn("Traduction de la pièce jointe {} en échec : {}", source.getId(), e.getMessage());
            throw new TaskFailedException(TranslationErrors.message(e));
        }
        if (document == null) {
            throw new TaskFailedException(TranslationErrors.JOB_FAILED);
        }

        var translated = save(task, translatedFilename(source.getFilename(), language, format), document, format);
        return JsonNodeFactory.instance.objectNode()
                .put("attachmentId", translated.getId())
                .put("filename", translated.getFilename());
    }

    private AttachmentEntity save(Task task, String filename, TranslatedDocument document, OutputFormat format) {
        boolean markdown = format == OutputFormat.MARKDOWN;
        boolean pipeline = !markdown && attachmentOcrProperties.usePipeline();
        return transactionTemplate.execute(status -> {
            var entity = new AttachmentEntity();
            entity.setConversationId(task.conversationId());
            entity.setUserId(task.userId());
            entity.setFilename(filename);
            entity.setFileSize((long) document.content().length);
            entity.setFileBytes(document.content());
            entity.setContent(markdown ? document.contentAsString() : null);
            entity.setStatus(markdown ? AttachmentStatus.PROCESSED : AttachmentStatus.PENDING);
            entity.setNextPollAt(pipeline ? LocalDateTime.now() : null);
            var saved = attachmentRepository.save(entity);
            if (!markdown) {
                // Extraction du texte après le commit, comme pour un upload (pipeline ou OCR LLM).
                eventPublisher.publishEvent(new AttachmentUploadedEvent(saved.getId(), pipeline));
            }
            return saved;
        });
    }

    /**
     * {@code rapport.pdf} traduit en allemand au format PDF : {@code rapport (DE).pdf}, le nom de base étant raccourci
     * pour tenir dans {@value #FILENAME_MAX_LENGTH} caractères ({@code attachment.filename}).
     */
    static String translatedFilename(String filename, String language, OutputFormat format) {
        int dot = filename.lastIndexOf('.');
        var base = dot > 0 ? filename.substring(0, dot) : filename;
        var suffix = " (%s)%s".formatted(language.toUpperCase(Locale.ROOT), format.extension());
        int maxBase = FILENAME_MAX_LENGTH - suffix.length();
        if (base.length() > maxBase) {
            base = base.substring(0, Character.isHighSurrogate(base.charAt(maxBase - 1)) ? maxBase - 1 : maxBase);
        }
        return base + suffix;
    }
}
