package zas.admin.zec.backend.actions.mail;

import jakarta.mail.BodyPart;
import jakarta.mail.Message;
import jakarta.mail.Multipart;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.mail.MailSendException;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.util.unit.DataSize;
import zas.admin.zec.backend.actions.mail.MailSendService.Attachment;
import zas.admin.zec.backend.actions.mail.MailSendService.OutgoingMail;
import zas.admin.zec.backend.config.properties.ZiaMailProperties;
import zas.admin.zec.backend.persistence.entity.MailLogEntity;
import zas.admin.zec.backend.persistence.repository.MailLogRepository;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** F25b : envoi d'un mail approuvé (expéditeur, corps HTML et texte, pièces jointes) et journal sans le corps. */
class MailSendServiceTest {

    private static final String USER_ADDRESS = "anne.dupont@zas.admin.ch";
    private static final String BODY = "Bonjour,\n\n**Rapport** joint. <script>alert(1)</script> "
            + "![logo *AVS*](https://tiers.example/pixel.png?c=secret)";
    private static final OutgoingMail MAIL = new OutgoingMail(USER_ADDRESS, List.of("paul.martin@zas.admin.ch"),
            List.of("eva.rossi@zas.admin.ch"), "Rapport mensuel", BODY,
            List.of(new Attachment("rapport.pdf", "application/pdf", new byte[]{1, 2, 3})));

    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private final MailLogRepository mailLogs = mock(MailLogRepository.class);
    private final MimeMessage message = new MimeMessage((Session) null);

    @BeforeEach
    void setUp() {
        when(mailSender.createMimeMessage()).thenReturn(message);
    }

    private MailSendService service(boolean sendAsUser) {
        return new MailSendService(mailSender, mailLogs, new ZiaMailProperties(true, "no-reply-zia@zas.admin.ch",
                List.of("zas.admin.ch"), new ZiaMailProperties.Verification(Duration.ofMinutes(15), 5,
                Duration.ofSeconds(60)), 20, DataSize.ofMegabytes(10), sendAsUser));
    }

    private MailLogEntity journal() {
        var captor = ArgumentCaptor.forClass(MailLogEntity.class);
        verify(mailLogs).save(captor.capture());
        return captor.getValue();
    }

    private static List<BodyPart> leaves(Multipart multipart) throws Exception {
        var parts = new ArrayList<BodyPart>();
        for (int i = 0; i < multipart.getCount(); i++) {
            var part = multipart.getBodyPart(i);
            if (part.getContent() instanceof Multipart nested) {
                parts.addAll(leaves(nested));
            } else {
                parts.add(part);
            }
        }
        return parts;
    }

    @Test
    void sendsFromTheUserAddressInHtmlAndTextAndJournalsWithoutTheBody() throws Exception {
        assertThat(service(true).send("u1", "c1", MAIL)).isTrue();

        verify(mailSender).send(message);
        assertThat(message.getFrom()).containsExactly(new InternetAddress(USER_ADDRESS));
        assertThat(message.getRecipients(Message.RecipientType.TO))
                .containsExactly(new InternetAddress("paul.martin@zas.admin.ch"));
        assertThat(message.getRecipients(Message.RecipientType.CC))
                .containsExactly(new InternetAddress("eva.rossi@zas.admin.ch"));
        assertThat(message.getSubject()).isEqualTo("Rapport mensuel");
        var parts = leaves((Multipart) message.getContent());
        assertThat(parts).hasSize(3);
        assertThat(parts.get(0).getContent()).isEqualTo(BODY);
        assertThat((String) parts.get(1).getContent())
                .contains("<strong>Rapport</strong>", "&lt;script&gt;", "logo AVS")
                .doesNotContain("<script>", "<img", "tiers.example");
        assertThat(parts.get(2).getFileName()).isEqualTo("rapport.pdf");

        var entry = journal();
        assertThat(entry.getUserUuid()).isEqualTo("u1");
        assertThat(entry.getConversationId()).isEqualTo("c1");
        assertThat(entry.getRecipients()).isEqualTo("paul.martin@zas.admin.ch, eva.rossi@zas.admin.ch");
        assertThat(entry.getSubject()).isEqualTo("Rapport mensuel");
        assertThat(entry.getAttachments()).isEqualTo("rapport.pdf (3 o)");
        assertThat(entry.getStatus()).isEqualTo(MailLogEntity.Status.SENT);
        assertThat(entry.getError()).isNull();
        assertThat(entry.getSentAt()).isNotNull();
    }

    @Test
    void withoutSendingAsTheUserTheMailComesFromZiaWithTheUserInReplyTo() throws Exception {
        assertThat(service(false).send("u1", "c1", new OutgoingMail(USER_ADDRESS, List.of("paul.martin@zas.admin.ch"),
                List.of(), "Objet", "Corps", List.of()))).isTrue();

        assertThat(message.getFrom()).containsExactly(new InternetAddress("no-reply-zia@zas.admin.ch"));
        assertThat(message.getReplyTo()).containsExactly(new InternetAddress(USER_ADDRESS));
        assertThat(message.getRecipients(Message.RecipientType.CC)).isNull();
        assertThat(journal().getAttachments()).isNull();
    }

    /** F25d : l'utilisateur reçoit sa copie de l'envoi en Cci, sauf s'il est déjà destinataire. */
    @Test
    void theUserGetsABlindCopyUnlessAlreadyARecipient() throws Exception {
        service(true).send("u1", "c1", MAIL);
        assertThat(message.getRecipients(Message.RecipientType.BCC)).containsExactly(new InternetAddress(USER_ADDRESS));

        var own = new MimeMessage((Session) null);
        when(mailSender.createMimeMessage()).thenReturn(own);
        service(true).send("u1", "c1", new OutgoingMail(USER_ADDRESS, List.of("paul.martin@zas.admin.ch"),
                List.of(USER_ADDRESS), "Objet", "Corps", List.of()));
        assertThat(own.getRecipients(Message.RecipientType.BCC)).isNull();
    }

    /** F25d : brouillon .eml non envoyé, sans expéditeur, avec le corps et les pièces jointes ; ni envoi ni journal. */
    @Test
    void draftIsAnUnsentEmlWithoutSenderNorJournal() throws Exception {
        var eml = service(true).draft(new OutgoingMail(null, List.of(), List.of("eva.rossi@zas.admin.ch"),
                "Rapport mensuel", BODY, MAIL.attachments()));

        var parsed = new MimeMessage((Session) null, new java.io.ByteArrayInputStream(eml));
        assertThat(parsed.getHeader("X-Unsent")).containsExactly("1");
        assertThat(parsed.getFrom()).isNull();
        assertThat(parsed.getRecipients(Message.RecipientType.TO)).isNull();
        assertThat(parsed.getRecipients(Message.RecipientType.CC))
                .containsExactly(new InternetAddress("eva.rossi@zas.admin.ch"));
        assertThat(parsed.getSubject()).isEqualTo("Rapport mensuel");
        var parts = leaves((Multipart) parsed.getContent());
        assertThat((String) parts.get(1).getContent()).contains("<strong>Rapport</strong>");
        assertThat(parts.get(2).getFileName()).isEqualTo("rapport.pdf");
        verify(mailSender, never()).send(any(MimeMessage.class));
        verify(mailLogs, never()).save(any());
    }

    @Test
    void failedSendIsJournaledAsFailed() {
        doThrow(new MailSendException("relais injoignable")).when(mailSender).send(any(MimeMessage.class));

        assertThat(service(true).send("u1", "c1", MAIL)).isFalse();

        var entry = journal();
        assertThat(entry.getStatus()).isEqualTo(MailLogEntity.Status.FAILED);
        assertThat(entry.getError()).isEqualTo("MailSendException");
    }

    @Test
    void unsavedJournalDoesNotFailTheSentMail() {
        when(mailLogs.save(any())).thenThrow(new DataAccessResourceFailureException("db down"))
                .thenThrow(new CannotCreateTransactionException("no connection"));

        assertThat(service(true).send("u1", "c1", MAIL)).isTrue();
        assertThat(service(true).send("u1", "c1", MAIL)).isTrue();
    }
}
