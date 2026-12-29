package zas.admin.zec.backend.actions.mail;

import org.springframework.http.MediaType;
import org.springframework.http.MediaTypeFactory;
import org.springframework.stereotype.Component;
import zas.admin.zec.backend.actions.artifact.Artifact;
import zas.admin.zec.backend.actions.artifact.ArtifactController;
import zas.admin.zec.backend.actions.artifact.ArtifactException;
import zas.admin.zec.backend.actions.artifact.ArtifactExporter;
import zas.admin.zec.backend.actions.artifact.ArtifactService;
import zas.admin.zec.backend.actions.artifact.PresentationRenderer;
import zas.admin.zec.backend.actions.converse.AttachmentStatus;
import zas.admin.zec.backend.config.properties.ZiaMailProperties;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;

import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.UUID;

/**
 * Pièces jointes d'un mail (F25b, F25d) : artefacts de la conversation de l'utilisateur, exportés au format demandé,
 * ou fichiers joints à cette conversation, dans la limite de {@code zia.mail.max-attachments-size}.
 */
@Component
public class MailAttachments {

    /** Pièce jointe demandée : un artefact ({@code artifactId}, {@code format} facultatif) ou un fichier joint. */
    public record Reference(String artifactId, String format, String filename) {}

    private static final String PPTX = "pptx";

    private final ArtifactService artifactService;
    private final ArtifactExporter exporter;
    private final PresentationRenderer renderer;
    private final AttachmentRepository attachmentRepository;
    private final ZiaMailProperties properties;

    public MailAttachments(ArtifactService artifactService, ArtifactExporter exporter, PresentationRenderer renderer,
                           AttachmentRepository attachmentRepository, ZiaMailProperties properties) {
        this.artifactService = artifactService;
        this.exporter = exporter;
        this.renderer = renderer;
        this.attachmentRepository = attachmentRepository;
        this.properties = properties;
    }

    /** @throws MailRequestException pièce jointe introuvable, indisponible ou trop volumineuse */
    public List<MailSendService.Attachment> resolve(String userId, String conversationId, List<Reference> requested) {
        if (requested == null || requested.isEmpty()) {
            return List.of();
        }
        List<AttachmentRepository.AttachmentFile> uploads = null;
        var files = new ArrayList<MailSendService.Attachment>();
        long maxSize = properties.maxAttachmentsSize().toBytes();
        long totalSize = 0;
        // Référence répétée : jointe une seule fois, sans export redondant.
        for (var item : requested.stream().filter(Objects::nonNull).distinct().toList()) {
            MailSendService.Attachment file;
            if (hasText(item.artifactId())) {
                file = artifact(userId, conversationId, item);
            } else if (hasText(item.filename())) {
                if (uploads == null) {
                    uploads = attachmentRepository.findFilesByConversationIdAndUserId(conversationId, userId);
                }
                var upload = upload(uploads, item.filename().strip());
                if (totalSize + upload.getFileSize() > maxSize) {
                    throw tooLarge();
                }
                file = load(upload);
            } else {
                throw new MailRequestException("pièce jointe sans artifactId ni filename.");
            }
            totalSize += file.content().length;
            if (totalSize > maxSize) {
                throw tooLarge();
            }
            files.add(file);
        }
        return files;
    }

    private MailRequestException tooLarge() {
        return new MailRequestException("pièces jointes trop volumineuses (%d Mo au plus au total)."
                .formatted(properties.maxAttachmentsSize().toMegabytes()));
    }

    private MailSendService.Attachment artifact(String userId, String conversationId, Reference item) {
        var unknown = new MailRequestException("artefact « %s » introuvable dans cette conversation."
                .formatted(item.artifactId()));
        Artifact artifact;
        try {
            artifact = artifactService.get(userId, conversationId, UUID.fromString(item.artifactId().strip()));
        } catch (IllegalArgumentException | ArtifactException e) {
            throw unknown;
        }
        var name = ArtifactController.filename(artifact.title());
        try {
            if (Artifact.PRESENTATION.equals(artifact.type())) {
                if (hasText(item.format()) && !PPTX.equalsIgnoreCase(item.format().strip())) {
                    throw new MailRequestException("une présentation se joint au format pptx.");
                }
                return new MailSendService.Attachment(name + "." + PPTX, ArtifactController.PPTX_MEDIA_TYPE,
                        renderer.pptx(artifact));
            }
            var format = hasText(item.format()) ? ArtifactExporter.Format.of(item.format())
                    : ArtifactExporter.Format.DOCX;
            return new MailSendService.Attachment(name + "." + format.extension(), format.mediaType(),
                    exporter.export(artifact, format));
        } catch (ArtifactException e) {
            throw new MailRequestException("pièce jointe « %s » : %s".formatted(artifact.title(), e.detail()));
        }
    }

    /**
     * Fichier joint de nom exact (sans casse) et unique : le fichier joint est celui que l'utilisateur a relu dans le
     * brouillon, jamais un nom approchant.
     */
    private static AttachmentRepository.AttachmentFile upload(List<AttachmentRepository.AttachmentFile> uploads,
                                                              String filename) {
        var exact = uploads.stream().filter(upload -> filename.equalsIgnoreCase(upload.getFilename())).toList();
        if (exact.size() != 1) {
            var names = uploads.stream().map(AttachmentRepository.AttachmentFile::getFilename).distinct().toList();
            throw new MailRequestException((exact.isEmpty() ? "aucun fichier joint nommé exactement « %s »"
                    : "plusieurs fichiers joints nommés « %s »").formatted(filename)
                    + (names.isEmpty() ? " (aucun fichier joint à la conversation)."
                    : exact.isEmpty() ? " ; fichiers disponibles : " + String.join(", ", names) + "."
                    : " ; demandez à l'utilisateur de lever l'ambiguïté."));
        }
        var upload = exact.getFirst();
        if (upload.getStatus() != AttachmentStatus.PROCESSED) {
            throw new MailRequestException(unavailable(upload.getFilename()));
        }
        return upload;
    }

    private MailSendService.Attachment load(AttachmentRepository.AttachmentFile upload) {
        var bytes = attachmentRepository.findFileBytesById(upload.getId())
                .orElseThrow(() -> new MailRequestException(unavailable(upload.getFilename())));
        var contentType = MediaTypeFactory.getMediaType(upload.getFilename())
                .orElse(MediaType.APPLICATION_OCTET_STREAM).toString();
        return new MailSendService.Attachment(upload.getFilename(), contentType, bytes);
    }

    private static String unavailable(String filename) {
        return "le fichier « %s » n'est pas disponible (traitement en cours ou en échec).".formatted(filename);
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
