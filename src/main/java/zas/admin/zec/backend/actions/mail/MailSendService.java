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

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.List;
import java.util.stream.Collectors;
import java.util.stream.Stream;

/**
 * Envoi d'un mail rédigé dans le chat et approuvé par l'utilisateur (F25b), depuis son adresse validée (ou depuis
 * {@code zia.mail.from} avec son adresse en Reply-To si {@code zia.mail.send-as-user} est faux). Le corps Markdown est
 * envoyé en HTML, avec le Markdown en texte brut. Chaque envoi est journalisé ({@code mail_log}), sans le corps.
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

    /** Envoie le mail (synchrone) et le journalise. @return {@code false} si l'envoi a échoué */
    public boolean send(String userId, String conversationId, OutgoingMail mail) {
        String error = null;
        try {
            var message = mailSender.createMimeMessage();
            var helper = new MimeMessageHelper(message, true, StandardCharsets.UTF_8.name());
            if (properties.sendAsUser()) {
                helper.setFrom(mail.userAddress());
            } else {
                helper.setFrom(properties.from());
                helper.setReplyTo(mail.userAddress());
            }
            helper.setTo(mail.to().toArray(String[]::new));
            if (!mail.cc().isEmpty()) {
                helper.setCc(mail.cc().toArray(String[]::new));
            }
            helper.setSubject(mail.subject());
            helper.setText(mail.body(), HTML.formatted(ArtifactExporter.toHtml(mail.body())));
            for (var attachment : mail.attachments()) {
                helper.addAttachment(attachment.filename(), new ByteArrayResource(attachment.content()),
                        attachment.contentType());
            }
            mailSender.send(message);
            log.info("Mail envoyé depuis la conversation {} ({} destinataire(s), {} pièce(s) jointe(s))",
                    conversationId, mail.to().size() + mail.cc().size(), mail.attachments().size());
        } catch (MailException | MessagingException e) {
            error = e.getClass().getSimpleName();
            log.warn("Envoi d'un mail depuis la conversation {} impossible ({})", conversationId, error);
        }
        journal(userId, conversationId, mail, error);
        return error == null;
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
