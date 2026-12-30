package zas.admin.zec.backend.actions.mail;

import jakarta.mail.MessagingException;
import lombok.extern.slf4j.Slf4j;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.dao.DataAccessException;
import org.springframework.mail.MailException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.mail.javamail.MimeMessageHelper;
import org.springframework.stereotype.Service;
import org.springframework.transaction.TransactionException;
import zas.admin.zec.backend.actions.artifact.ArtifactExporter;
import zas.admin.zec.backend.config.properties.ZiaMailProperties;
import zas.admin.zec.backend.persistence.entity.MailLogEntity;
import zas.admin.zec.backend.persistence.repository.MailLogRepository;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Envoi d'un mail rédigé dans le chat et approuvé par l'utilisateur (F25b), depuis son adresse validée (ou depuis
 * {@code zia.mail.from} avec son adresse en Reply-To si {@code zia.mail.send-as-user} est faux). Le corps Markdown est
 * envoyé en HTML, avec le Markdown en texte brut. Chaque envoi est journalisé ({@code mail_log}), sans le corps.
 * F25d : le même mail peut aussi être rendu en brouillon {@code .eml} à ouvrir dans Outlook ({@link #draft}).
 */
@Slf4j
@Service
public class MailSendService {

    /** Mail à envoyer : adresses déjà validées, corps en Markdown. */
    public record OutgoingMail(String userAddress, List<String> to, List<String> cc, String subject, String body,
                               List<Attachment> attachments) {}

    public record Attachment(String filename, String contentType, byte[] content) {}

    private static final String HTML = "<html><head><meta charset=\"UTF-8\"/></head><body>%s</body></html>";

    private final JavaMailSender mailSender;
    private final MailLogRepository mailLogs;
    private final ZiaMailProperties properties;

    public MailSendService(JavaMailSender mailSender, MailLogRepository mailLogs, ZiaMailProperties properties) {
        this.mailSender = mailSender;
        this.mailLogs = mailLogs;
        this.properties = properties;
    }

    /**
     * Envoie le mail (synchrone), avec l'utilisateur en copie cachée (sa copie de l'envoi), et le journalise.
     *
     * @return {@code false} si l'envoi a échoué
     */
    public boolean send(String userId, String conversationId, OutgoingMail mail) {
        String error = null;
        try {
            var helper = compose(mail);
            if (properties.sendAsUser()) {
                helper.setFrom(mail.userAddress());
            } else {
                helper.setFrom(properties.from());
                helper.setReplyTo(mail.userAddress());
            }
            if (!mail.to().contains(mail.userAddress()) && !mail.cc().contains(mail.userAddress())) {
                helper.setBcc(mail.userAddress());
            }
            mailSender.send(helper.getMimeMessage());
            log.info("Mail envoyé depuis la conversation {} ({} destinataire(s), {} pièce(s) jointe(s))",
                    conversationId, mail.to().size() + mail.cc().size(), mail.attachments().size());
        } catch (MailException | MessagingException e) {
            error = e.getClass().getSimpleName();
            log.warn("Envoi d'un mail depuis la conversation {} impossible ({})", conversationId, error);
        }
        journal(userId, conversationId, mail, error);
        return error == null;
    }

    /**
     * Brouillon à ouvrir dans Outlook (F25d) : message non envoyé ({@code X-Unsent: 1}, sans expéditeur), qu'Outlook
     * ouvre comme un nouveau message à terminer et envoyer depuis la boîte de l'utilisateur. Rien n'est envoyé ni
     * journalisé.
     *
     * @return le message au format {@code .eml} (RFC 822)
     */
    public byte[] draft(OutgoingMail mail) {
        try {
            var message = compose(mail).getMimeMessage();
            message.setHeader("X-Unsent", "1");
            var eml = new ByteArrayOutputStream();
            message.writeTo(eml);
            return eml.toByteArray();
        } catch (MessagingException | IOException e) {
            throw new IllegalStateException("Brouillon de mail impossible à composer", e);
        }
    }

    /** Destinataires, objet, corps (HTML et Markdown en texte brut) et pièces jointes, sans expéditeur. */
    private MimeMessageHelper compose(OutgoingMail mail) throws MessagingException {
        var helper = new MimeMessageHelper(mailSender.createMimeMessage(), true, StandardCharsets.UTF_8.name());
        if (!mail.to().isEmpty()) {
            helper.setTo(mail.to().toArray(String[]::new));
        }
        if (!mail.cc().isEmpty()) {
            helper.setCc(mail.cc().toArray(String[]::new));
        }
        helper.setSubject(mail.subject());
        helper.setText(mail.body(), HTML.formatted(ArtifactExporter.toHtml(mail.body())));
        for (var attachment : mail.attachments()) {
            helper.addAttachment(attachment.filename(), new ByteArrayResource(attachment.content()),
                    attachment.contentType());
        }
        return helper;
    }

    private void journal(String userId, String conversationId, OutgoingMail mail, String error) {
        var entry = new MailLogEntity();
        entry.setUserUuid(userId);
        entry.setConversationId(conversationId);
        entry.setRecipients(String.join(", ", Stream.concat(mail.to().stream(), mail.cc().stream()).toList()));
        entry.setSubject(mail.subject());
        entry.setAttachments(mail.attachments().isEmpty() ? null : mail.attachments().stream()
                .map(attachment -> "%s (%d o)".formatted(attachment.filename(), attachment.content().length))
                .collect(Collectors.joining(", ")));
        entry.setStatus(error == null ? MailLogEntity.Status.SENT : MailLogEntity.Status.FAILED);
        entry.setError(error);
        entry.setSentAt(Instant.now());
        try {
            mailLogs.save(entry);
        } catch (DataAccessException | TransactionException e) {
            log.warn("Journalisation d'un mail de la conversation {} impossible ({})", conversationId,
                    e.getClass().getSimpleName());
        }
    }
}
