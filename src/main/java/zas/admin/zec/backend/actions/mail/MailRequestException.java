package zas.admin.zec.backend.actions.mail;

/**
 * Mail refusé (destinataire, pièce jointe, taille), avec la raison en clair : rendue à l'agent par {@code send_email}
 * (F25b), ou en 400 par le brouillon Outlook (F25d).
 */
public class MailRequestException extends RuntimeException {

    public MailRequestException(String reason) {
        super(reason, null, false, false);
    }
}
