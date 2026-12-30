package zas.admin.zec.backend.actions.converse;

import lombok.extern.slf4j.Slf4j;
import org.springframework.scheduling.annotation.Async;
import org.springframework.stereotype.Service;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import org.springframework.transaction.support.TransactionTemplate;
import zas.admin.zec.backend.actions.summarize.LlmOcrService;
import zas.admin.zec.backend.actions.upload.EmbeddingServiceClient;
import zas.admin.zec.backend.actions.upload.validation.UploadErrorCode;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;

import java.io.IOException;

/**
 * Service dédié au traitement asynchrone des pièces jointes : OCR LLM des images (et des PDF si
 * {@code attachment-ocr.engine=llm}), déclenchement de l'extraction des PDF par le pdf-ocr-pipeline
 * ({@link AttachmentJobProcessor}) et annulation de ses jobs à la suppression.
 * Séparé de {@link ConversationService} pour permettre l'utilisation correcte du proxy Spring avec {@code @Async}.
 *
 * <p>Utilise {@link TransactionTemplate} (transactions programmatiques) plutôt que {@code @Transactional}
 * pour éviter les problèmes liés à la combinaison {@code @Async + @Transactional} :</p>
 * <ul>
 *   <li>La connexion DB n'est pas maintenue pendant l'appel OCR LLM (potentiellement long)</li>
 *   <li>Les mises à jour de statut FAILED sont commitées indépendamment du traitement principal</li>
 * </ul>
 *
 * <p><strong>Cycle de vie MultipartFile :</strong> ce processor ne reçoit jamais de {@code MultipartFile}.
 * Il travaille uniquement sur les bytes déjà persistés en base (via l'ID de l'entité), ce qui garantit
 * qu'il n'est pas affecté par la libération du stockage temporaire après le retour HTTP 202.</p>
 */
@Slf4j
@Service
public class AttachmentAsyncProcessor {

    private final AttachmentRepository attachmentRepository;
    private final LlmOcrService ocrService;
    private final TransactionTemplate transactionTemplate;
    private final AttachmentJobProcessor jobProcessor;
    private final EmbeddingServiceClient pipelineClient;

    public AttachmentAsyncProcessor(AttachmentRepository attachmentRepository,
                                    LlmOcrService ocrService,
                                    TransactionTemplate transactionTemplate,
                                    AttachmentJobProcessor jobProcessor,
                                    EmbeddingServiceClient pipelineClient) {

        this.attachmentRepository = attachmentRepository;
        this.ocrService = ocrService;
        this.transactionTemplate = transactionTemplate;
        this.jobProcessor = jobProcessor;
        this.pipelineClient = pipelineClient;
    }

    /**
     * Listener déclenché après le commit de la transaction d'attache des pièces jointes.
     * Garantit que l'entité {@code PENDING} est visible en base avant le traitement async,
     * et évite tout OCR orphelin si la transaction a été rollback.
     * <p>
     * Les PDF routés vers le pdf-ocr-pipeline sont soumis immédiatement s'ils ne sont pas déjà réservés par
     * {@link AttachmentJobPoller}, qui assure ensuite le suivi (et la reprise après redémarrage).
     */
    @Async("asyncExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAttachmentUploaded(AttachmentUploadedEvent event) {
        if (event.pipeline()) {
            if (jobProcessor.claim(event.attachmentId())) {
                jobProcessor.process(event.attachmentId());
            }
            return;
        }
        processOcr(event.attachmentId());
    }

    /**
     * Annule (best-effort) les jobs pdf-ocr-pipeline des pièces jointes supprimées, après commit de la suppression.
     */
    @Async("asyncExecutor")
    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onAttachmentJobsCancelled(AttachmentJobsCancelledEvent event) {
        event.jobIds().forEach(jobId -> pipelineClient.cancelQuietly(jobId, event.userId()));
    }

    /**
     * Exécute l'OCR d'une pièce jointe.
     * <ol>
     *   <li>Transaction 1 : charge les bytes depuis la base (le MultipartFile a déjà été libéré)</li>
     *   <li>Hors transaction : appel OCR LLM (pas de connexion DB maintenue)</li>
     *   <li>Transaction 2 : persiste le contenu OCR et passe le statut à {@link AttachmentStatus#PROCESSED}</li>
     *   <li>En cas d'erreur : transaction indépendante pour passer le statut à {@link AttachmentStatus#FAILED}</li>
     * </ol>
     *
     * @param attachmentId l'ID de l'entité {@code AttachmentEntity} à traiter
     */
    public void processOcr(Long attachmentId) {
        log.info("Démarrage du traitement OCR asynchrone pour la pièce jointe ID: {}", attachmentId);

        try {
            // Transaction 1 : lecture des bytes depuis la base
            var fileBytes = transactionTemplate.execute(status -> {
                var entity = attachmentRepository.findById(attachmentId)
                        .orElseThrow(() -> new RuntimeException("Pièce jointe introuvable: " + attachmentId));
                return entity.getFileBytes();
            });

            // Hors transaction : appel OCR LLM (potentiellement long, pas de connexion DB maintenue).
            // Pour un PDF multi-page, l'extraction est interrompue entre deux pages si la pièce jointe
            // a été supprimée entre-temps (annulation) : évite de poursuivre des appels LLM inutiles.
            var content = ocrService.ocrFile(fileBytes, () -> attachmentRepository.existsById(attachmentId));

            // Transaction 2 : persistance du contenu OCR + statut PROCESSED
            transactionTemplate.executeWithoutResult(status -> {
                var entity = attachmentRepository.findById(attachmentId)
                        .orElseThrow(() -> new RuntimeException("Pièce jointe introuvable: " + attachmentId));
                entity.setContent(content);
                entity.setStatus(AttachmentStatus.PROCESSED);
                attachmentRepository.save(entity);
            });

            log.info("OCR terminé avec succès pour la pièce jointe ID: {}", attachmentId);

        } catch (Exception e) {
            var errorCode = toErrorCode(e);
            log.error("Erreur lors du traitement OCR pour la pièce jointe ID: {} [{}]", attachmentId, errorCode, e);
            markFailedSafely(attachmentId, errorCode);
        }
    }

    /**
     * Traduit l'erreur OCR en code renvoyé au client lors du polling.
     */
    static UploadErrorCode toErrorCode(Exception e) {
        return switch (e) {
            case LlmOcrService.UnsupportedFileTypeException _ -> UploadErrorCode.FILE_TYPE_UNSUPPORTED;
            // PDF corrompu / chiffré ou image illisible
            case IOException _ -> UploadErrorCode.FILE_CONTENT_INVALID;
            default -> UploadErrorCode.OCR_FAILED;
        };
    }

    /**
     * Passe la pièce jointe en {@link AttachmentStatus#FAILED} dans une transaction indépendante.
     * Ne propage pas d'exception pour ne pas masquer l'erreur originale.
     */
    private void markFailedSafely(Long attachmentId, UploadErrorCode errorCode) {
        try {
            transactionTemplate.executeWithoutResult(txStatus ->
                    attachmentRepository.findById(attachmentId).ifPresent(entity -> {
                        entity.setStatus(AttachmentStatus.FAILED);
                        entity.setErrorCode(errorCode);
                        attachmentRepository.save(entity);
                    })
            );
        } catch (Exception ex) {
            log.error("Impossible de mettre à jour le statut de la pièce jointe ID: {} vers {}", attachmentId, AttachmentStatus.FAILED, ex);
        }
    }
}

