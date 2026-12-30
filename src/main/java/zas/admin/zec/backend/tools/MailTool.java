package zas.admin.zec.backend.tools;

import lombok.extern.slf4j.Slf4j;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.ai.tool.annotation.Tool;
import org.springframework.ai.tool.annotation.ToolParam;
import org.springframework.stereotype.Component;
import zas.admin.zec.backend.actions.mail.MailAttachments;
import zas.admin.zec.backend.actions.mail.MailRequestException;
import zas.admin.zec.backend.actions.mail.MailSendService;
import zas.admin.zec.backend.actions.mail.UserEmailException;
import zas.admin.zec.backend.actions.mail.UserEmailService;
import zas.admin.zec.backend.config.properties.ZiaMailProperties;

import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

/**
 * Tool {@code send_email} (F25b) : propose un mail rédigé par l'agent. Chaque appel est soumis à l'approbation de
 * l'utilisateur ({@link ToolApprovalService}, tool modifiable) : il relit le brouillon dans une carte, peut le modifier,
 * puis l'ouvre dans Outlook pour l'envoyer lui-même (F25d, l'appel n'est alors pas exécuté), l'envoie depuis ZIA avec
 * son adresse validée (F25a) ou l'annule. Envoi depuis ZIA : destinataires dans les domaines autorisés, pièces jointes
 * tirées des artefacts et des fichiers de la conversation ({@link MailAttachments}).
 */
@Slf4j
@Component
public class MailTool {

    public static final String NAME = "send_email";

    static final String CONTEXT_MISSING = "<error>Envoi impossible : contexte de conversation manquant.</error>";
    static final String NO_ADDRESS = "<error>Envoi impossible : l'utilisateur n'a pas validé son adresse mail. "
            + "Invitez-le à la valider (« Mon adresse e-mail », en-tête) ou à ouvrir le brouillon dans Outlook."
            + "</error>";
    static final String SEND_FAILED = "<error>Envoi impossible : le serveur de messagerie a refusé le mail. "
            + "Informez-en l'utilisateur ; ne réessayez que s'il le demande.</error>";
    private static final String REFUSED = "<error>Envoi impossible : %s</error>";

    /** Pièce jointe : un artefact de la conversation ({@code artifactId}) ou un fichier joint ({@code filename}). */
    public record Attachment(
            @ToolParam(description = "Identifiant d'un artefact de la conversation (document ou présentation).",
                    required = false) String artifactId,
            @ToolParam(description = "Format de l'artefact : docx (par défaut) ou pdf pour un document, pptx pour "
                    + "une présentation.", required = false) String format,
            @ToolParam(description = "Nom exact d'un fichier joint à la conversation par l'utilisateur.", required = false)
            String filename) {}

    private final UserEmailService userEmailService;
    private final MailSendService mailSendService;
    private final MailAttachments mailAttachments;
    private final ZiaMailProperties properties;

    public MailTool(UserEmailService userEmailService, MailSendService mailSendService, MailAttachments mailAttachments,
                    ZiaMailProperties properties) {
        this.userEmailService = userEmailService;
        this.mailSendService = mailSendService;
        this.mailAttachments = mailAttachments;
        this.properties = properties;
    }

    /**
     * Le tool peut être proposé à l'utilisateur : mails activés. Sans adresse validée, il peut ouvrir le brouillon dans
     * Outlook (F25d), pas l'envoyer depuis ZIA.
     */
    public boolean available(String userId) {
        return userId != null && userEmailService.enabled();
    }

    @Tool(name = NAME, description = """
            Propose à l'utilisateur un mail rédigé pour lui. À utiliser seulement quand il demande explicitement \
            d'écrire ou d'envoyer un mail. Rédiger un mail complet : objet et corps en Markdown, dans la langue de \
            l'utilisateur. Destinataires tirés de sa demande, jamais inventés ; sans adresse donnée (liste de \
            diffusion, collègue sans adresse), laisser « to » vide. Pièces jointes seulement si demandé : artefacts \
            de la conversation (artifactId) ou fichiers joints par l'utilisateur (filename). L'utilisateur relit le \
            brouillon, peut le modifier, puis l'ouvre dans Outlook pour l'envoyer lui-même, l'envoie depuis ZIA ou \
            l'annule.""")
    public String sendEmail(
            @ToolParam(description = "Adresses mail des destinataires ; vide si l'utilisateur n'en a pas donné.",
                    required = false) List<String> to,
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
                throw new MailRequestException("aucun destinataire (to).");
            }
            if (toAddresses.size() + ccAddresses.size() > properties.maxRecipients()) {
                throw new MailRequestException("%d destinataires au plus (to et cc).".formatted(properties.maxRecipients()));
            }
            if (subject == null || subject.isBlank() || body == null || body.isBlank()) {
                throw new MailRequestException("objet et corps du mail requis.");
            }
            var files = mailAttachments.resolve(scope.userId(), scope.conversationId(), references(attachments));
            var mail = new MailSendService.OutgoingMail(userAddress.get(), List.copyOf(toAddresses),
                    List.copyOf(ccAddresses), subject.replaceAll("\\s+", " ").strip(), body, files);
            if (!mailSendService.send(scope.userId(), scope.conversationId(), mail)) {
                return SEND_FAILED;
            }
            return confirmation(mail);
        } catch (MailRequestException e) {
            return REFUSED.formatted(e.getMessage());
        }
    }

    private static List<MailAttachments.Reference> references(List<Attachment> attachments) {
        return attachments == null ? List.of() : attachments.stream()
                .map(item -> item == null ? null
                        : new MailAttachments.Reference(item.artifactId(), item.format(), item.filename()))
                .toList();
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
                throw new MailRequestException("EMAIL_DOMAIN_NOT_ALLOWED".equals(e.getMessage())
                        ? "adresse « %s » hors des domaines autorisés (%s).".formatted(raw.strip(),
                        String.join(", ", properties.allowedDomains()))
                        : "adresse « %s » invalide (adresse seule attendue, ex. prenom.nom@domaine).".formatted(raw.strip()));
            }
        }
        return addresses;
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

}
