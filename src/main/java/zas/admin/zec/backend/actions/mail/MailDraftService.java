package zas.admin.zec.backend.actions.mail;

import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;

import java.util.LinkedHashSet;
import java.util.List;

/**
 * Brouillon de mail à ouvrir dans Outlook (F25d) : le mail relu dans la carte d'approbation de {@code send_email} est
 * rendu en {@code .eml} non envoyé, que l'utilisateur termine et envoie depuis sa boîte (éléments envoyés, listes de
 * diffusion, signature). Aucune adresse validée n'est requise et les domaines ne sont pas restreints : c'est
 * l'utilisateur qui envoie. Les pièces jointes sont celles de sa conversation ({@link MailAttachments}).
 */
@Service
public class MailDraftService {

    /** Brouillon tel que modifié dans la carte (mêmes champs que les arguments de {@code send_email}). */
    public record Draft(List<String> to, List<String> cc, String subject, String body,
                        List<MailAttachments.Reference> attachments) {}

    private final UserEmailService userEmailService;
    private final MailAttachments mailAttachments;
    private final MailSendService mailSendService;

    public MailDraftService(UserEmailService userEmailService, MailAttachments mailAttachments,
                            MailSendService mailSendService) {
        this.userEmailService = userEmailService;
        this.mailAttachments = mailAttachments;
        this.mailSendService = mailSendService;
    }

    /**
     * @return le brouillon au format {@code .eml}
     * @throws UserEmailException  {@code MAIL_DISABLED} (404) si les mails sont désactivés, {@code EMAIL_INVALID} (400)
     * @throws MailRequestException pièce jointe introuvable, indisponible ou trop volumineuse (400)
     */
    public byte[] eml(String userId, String conversationId, Draft draft) {
        if (!userEmailService.enabled()) {
            throw new UserEmailException(HttpStatus.NOT_FOUND, "MAIL_DISABLED");
        }
        var to = mailboxes(draft.to());
        var cc = mailboxes(draft.cc());
        cc.removeAll(to);
        var subject = draft.subject() == null ? "" : draft.subject().replaceAll("\\s+", " ").strip();
        var body = draft.body() == null ? "" : draft.body();
        var files = mailAttachments.resolve(userId, conversationId, draft.attachments());
        return mailSendService.draft(new MailSendService.OutgoingMail(null, List.copyOf(to), List.copyOf(cc), subject,
                body, files));
    }

    private LinkedHashSet<String> mailboxes(List<String> rawAddresses) {
        var addresses = new LinkedHashSet<String>();
        if (rawAddresses != null) {
            rawAddresses.stream()
                    .filter(raw -> raw != null && !raw.isBlank())
                    .forEach(raw -> addresses.add(userEmailService.mailbox(raw)));
        }
        return addresses;
    }
}
