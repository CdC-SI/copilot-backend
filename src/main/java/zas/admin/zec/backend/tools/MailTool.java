package zas.admin.zec.backend.tools;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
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
import zas.admin.zec.backend.actions.mail.MailSendService;
import zas.admin.zec.backend.actions.mail.UserEmailException;
import zas.admin.zec.backend.actions.mail.UserEmailService;
import zas.admin.zec.backend.config.properties.ZiaMailProperties;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;

import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;

/**
 * Tool {@code send_email} (F25b) : envoie un mail rédigé par l'agent, depuis l'adresse validée de l'utilisateur (F25a).
 * Chaque appel est soumis à son approbation : il relit le brouillon dans une carte, peut le modifier, puis l'envoie ou
 * l'annule ({@link ToolApprovalService}, tool modifiable). Destinataires dans les domaines autorisés, pièces jointes
 * tirées des artefacts et des fichiers de la conversation.
 */
@Slf4j
@Component
public class MailTool {

    public static final String NAME = "send_email";

    static final String CONTEXT_MISSING = "<error>Envoi impossible : contexte de conversation manquant.</error>";
    static final String NO_ADDRESS = "<error>Envoi impossible : l'envoi de mails est désactivé ou l'utilisateur n'a "
            + "pas validé son adresse mail (dans son profil).</error>";
    static final String SEND_FAILED = "<error>Envoi impossible : le serveur de messagerie a refusé le mail. "
            + "Informez-en l'utilisateur ; ne réessayez que s'il le demande.</error>";
    private static final String REFUSED = "<error>Envoi impossible : %s</error>";
    private static final String PPTX = "pptx";

    /** Pièce jointe : un artefact de la conversation ({@code artifactId}) ou un fichier joint ({@code filename}). */
    public record Attachment(
            @ToolParam(description = "Identifiant d'un artefact de la conversation (document ou présentation).",
                    required = false) String artifactId,
            @ToolParam(description = "Format de l'artefact : docx (par défaut) ou pdf pour un document, pptx pour "
                    + "une présentation.", required = false) String format,
            @ToolParam(description = "Nom exact d'un fichier joint à la conversation par l'utilisateur.", required = false)
            String filename) {}

    /** Demande refusée, avec la raison pour l'agent. */
    private static final class Refused extends RuntimeException {
        Refused(String reason) {
            super(reason, null, false, false);
        }
    }

    private final UserEmailService userEmailService;
    private final MailSendService mailSendService;
    private final ArtifactService artifactService;
    private final ArtifactExporter exporter;
    private final PresentationRenderer renderer;
    private final AttachmentRepository attachmentRepository;
    private final ZiaMailProperties properties;

    public MailTool(UserEmailService userEmailService, MailSendService mailSendService, ArtifactService artifactService,
                    ArtifactExporter exporter, PresentationRenderer renderer, AttachmentRepository attachmentRepository,
                    ZiaMailProperties properties) {
        this.userEmailService = userEmailService;
        this.mailSendService = mailSendService;
        this.artifactService = artifactService;
        this.exporter = exporter;
        this.renderer = renderer;
        this.attachmentRepository = attachmentRepository;
        this.properties = properties;
    }

    /** Le tool peut être proposé à l'utilisateur : envoi de mails activé et adresse validée. */
    public boolean available(String userId) {
        return userId != null && userEmailService.verifiedEmail(userId).isPresent();
    }

    @Tool(name = NAME, description = """
            Envoie un mail au nom de l'utilisateur, depuis son adresse. À utiliser seulement quand l'utilisateur \
            demande explicitement d'envoyer un mail. Rédiger un mail complet : objet et corps en Markdown, dans la \
            langue de l'utilisateur. Destinataires tirés de sa demande, jamais inventés. Pièces jointes seulement si \
            demandé : artefacts de la conversation (artifactId) ou fichiers joints par l'utilisateur (filename). \
            L'utilisateur relit le brouillon, peut le modifier, puis l'envoie ou l'annule.""")
    public String sendEmail(
            @ToolParam(description = "Adresses mail des destinataires.") List<String> to,
            @ToolParam(description = "Adresses mail en copie.", required = false) List<String> cc,
            @ToolParam(description = "Objet du mail.") String subject,
            @ToolParam(description = "Corps du mail en Markdown, avec formules d'appel et de politesse.") String body,
            @ToolParam(description = "Pièces jointes, seulement si l'utilisateur le demande.", required = false)
            List<Attachment> attachments,
            ToolContext toolContext) {
        var context = toolContext != null ? toolContext.getContext() : Map.<String, Object>of();
        if (!ToolCallBudget.tryAcquire(context, NAME)) {
            return ToolCallBudget.EXHAUSTED_MESSAGE;
        }
        var scope = ArtifactScope.of(context);
        if (scope == null) {
            return CONTEXT_MISSING;
        }
        var userAddress = userEmailService.verifiedEmail(scope.userId());
        if (userAddress.isEmpty()) {
            return NO_ADDRESS;
        }
        try {
            var toAddresses = addresses(to);
            var ccAddresses = addresses(cc);
            ccAddresses.removeAll(toAddresses);
            if (toAddresses.isEmpty()) {
                throw new Refused("aucun destinataire (to).");
            }
            if (toAddresses.size() + ccAddresses.size() > properties.maxRecipients()) {
                throw new Refused("%d destinataires au plus (to et cc).".formatted(properties.maxRecipients()));
            }
            if (subject == null || subject.isBlank() || body == null || body.isBlank()) {
                throw new Refused("objet et corps du mail requis.");
            }
            var mail = new MailSendService.OutgoingMail(userAddress.get(), List.copyOf(toAddresses),
                    List.copyOf(ccAddresses), subject.replaceAll("\\s+", " ").strip(), body, files(scope, attachments));
            if (!mailSendService.send(scope.userId(), scope.conversationId(), mail)) {
                return SEND_FAILED;
            }
            return confirmation(mail);
        } catch (Refused e) {
            return REFUSED.formatted(e.getMessage());
        }
    }

    /** Adresses normalisées, sans doublon ; refus à la première adresse invalide ou hors des domaines autorisés. */
    private LinkedHashSet<String> addresses(List<String> rawAddresses) {
        var addresses = new LinkedHashSet<String>();
        if (rawAddresses == null) {
            return addresses;
        }
        for (var raw : rawAddresses) {
            if (raw == null || raw.isBlank()) {
                continue;
            }
            try {
                addresses.add(userEmailService.address(raw));
            } catch (UserEmailException e) {
                throw new Refused("EMAIL_DOMAIN_NOT_ALLOWED".equals(e.getMessage())
                        ? "adresse « %s » hors des domaines autorisés (%s).".formatted(raw.strip(),
                        String.join(", ", properties.allowedDomains()))
                        : "adresse « %s » invalide (adresse seule attendue, ex. prenom.nom@domaine).".formatted(raw.strip()));
            }
        }
        return addresses;
    }

    private List<MailSendService.Attachment> files(ArtifactScope scope, List<Attachment> requested) {
        if (requested == null || requested.isEmpty()) {
            return List.of();
        }
        List<AttachmentRepository.AttachmentFile> uploads = null;
        var files = new ArrayList<MailSendService.Attachment>();
        long maxSize = properties.maxAttachmentsSize().toBytes();
        long totalSize = 0;
        for (var item : requested) {
            if (item == null) {
                continue;
            }
            MailSendService.Attachment file;
            if (hasText(item.artifactId())) {
                file = artifact(scope, item);
            } else if (hasText(item.filename())) {
                if (uploads == null) {
                    uploads = attachmentRepository.findFilesByConversationIdAndUserId(scope.conversationId(),
                            scope.userId());
                }
                var upload = upload(uploads, item.filename().strip());
                if (totalSize + upload.getFileSize() > maxSize) {
                    throw tooLarge();
                }
                file = load(upload);
            } else {
                throw new Refused("pièce jointe sans artifactId ni filename.");
            }
            totalSize += file.content().length;
            if (totalSize > maxSize) {
                throw tooLarge();
            }
            files.add(file);
        }
        return files;
    }

    private Refused tooLarge() {
        return new Refused("pièces jointes trop volumineuses (%d Mo au plus au total)."
                .formatted(properties.maxAttachmentsSize().toMegabytes()));
    }

    private MailSendService.Attachment artifact(ArtifactScope scope, Attachment item) {
        var unknown = new Refused("artefact « %s » introuvable dans cette conversation.".formatted(item.artifactId()));
        Artifact artifact;
        try {
            artifact = artifactService.get(scope.userId(), scope.conversationId(),
                    UUID.fromString(item.artifactId().strip()));
        } catch (IllegalArgumentException | ArtifactException e) {
            throw unknown;
        }
        var name = ArtifactController.filename(artifact.title());
        try {
            if (Artifact.PRESENTATION.equals(artifact.type())) {
                if (hasText(item.format()) && !PPTX.equalsIgnoreCase(item.format().strip())) {
                    throw new Refused("une présentation se joint au format pptx.");
                }
                return new MailSendService.Attachment(name + "." + PPTX, ArtifactController.PPTX_MEDIA_TYPE,
                        renderer.pptx(artifact));
            }
            var format = hasText(item.format()) ? ArtifactExporter.Format.of(item.format())
                    : ArtifactExporter.Format.DOCX;
            return new MailSendService.Attachment(name + "." + format.extension(), format.mediaType(),
                    exporter.export(artifact, format));
        } catch (ArtifactException e) {
            throw new Refused("pièce jointe « %s » : %s".formatted(artifact.title(), e.detail()));
        }
    }

    /**
     * Fichier joint de nom exact (sans casse) et unique : le fichier envoyé est celui que l'utilisateur a relu dans le
     * brouillon, jamais un nom approchant.
     */
    private static AttachmentRepository.AttachmentFile upload(List<AttachmentRepository.AttachmentFile> uploads,
                                                              String filename) {
        var exact = uploads.stream().filter(upload -> filename.equalsIgnoreCase(upload.getFilename())).toList();
        if (exact.size() != 1) {
            var names = uploads.stream().map(AttachmentRepository.AttachmentFile::getFilename).distinct().toList();
            throw new Refused((exact.isEmpty() ? "aucun fichier joint nommé exactement « %s »"
                    : "plusieurs fichiers joints nommés « %s »").formatted(filename)
                    + (names.isEmpty() ? " (aucun fichier joint à la conversation)."
                    : exact.isEmpty() ? " ; fichiers disponibles : " + String.join(", ", names) + "."
                    : " ; demandez à l'utilisateur de lever l'ambiguïté."));
        }
        var upload = exact.getFirst();
        if (upload.getStatus() != AttachmentStatus.PROCESSED) {
            throw new Refused(unavailable(upload.getFilename()));
        }
        return upload;
    }

    private MailSendService.Attachment load(AttachmentRepository.AttachmentFile upload) {
        var bytes = attachmentRepository.findFileBytesById(upload.getId())
                .orElseThrow(() -> new Refused(unavailable(upload.getFilename())));
        var contentType = MediaTypeFactory.getMediaType(upload.getFilename())
                .orElse(MediaType.APPLICATION_OCTET_STREAM).toString();
        return new MailSendService.Attachment(upload.getFilename(), contentType, bytes);
    }

    private static String unavailable(String filename) {
        return "le fichier « %s » n'est pas disponible (traitement en cours ou en échec).".formatted(filename);
    }

    private static String confirmation(MailSendService.OutgoingMail mail) {
        var text = new StringBuilder("Mail envoyé à ").append(String.join(", ", mail.to()));
        if (!mail.cc().isEmpty()) {
            text.append(", en copie ").append(String.join(", ", mail.cc()));
        }
        text.append(", objet « ").append(mail.subject()).append(" »");
        if (!mail.attachments().isEmpty()) {
            text.append(", pièces jointes : ").append(mail.attachments().stream()
                    .map(MailSendService.Attachment::filename).collect(Collectors.joining(", ")));
        }
        return text.append(". Confirmez brièvement l'envoi à l'utilisateur, sans recopier le mail.").toString();
    }

    private static boolean hasText(String value) {
        return value != null && !value.isBlank();
    }
}
