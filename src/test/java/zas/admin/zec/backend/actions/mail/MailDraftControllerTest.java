package zas.admin.zec.backend.actions.mail;

import jakarta.mail.Message;
import jakarta.mail.Session;
import jakarta.mail.internet.InternetAddress;
import jakarta.mail.internet.MimeMessage;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.security.authentication.TestingAuthenticationToken;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.util.unit.DataSize;
import zas.admin.zec.backend.actions.authorize.UserService;
import zas.admin.zec.backend.config.ExceptionsHandler;
import zas.admin.zec.backend.config.properties.ZiaMailProperties;
import zas.admin.zec.backend.persistence.repository.EmailVerificationRepository;
import zas.admin.zec.backend.persistence.repository.MailLogRepository;
import zas.admin.zec.backend.persistence.repository.UserRepository;

import java.io.ByteArrayInputStream;
import java.time.Duration;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.anyList;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** F25d : brouillon .eml à ouvrir dans Outlook, sans adresse validée ni restriction de domaine. */
class MailDraftControllerTest {

    private static final TestingAuthenticationToken JDOE = new TestingAuthenticationToken("jdoe", null);
    private static final String URL = "/api/conversations/c1/mail/draft";
    private static final MediaType EML = MediaType.parseMediaType("message/rfc822");

    private final UserService userService = mock(UserService.class);
    private final MailAttachments mailAttachments = mock(MailAttachments.class);
    private final JavaMailSender mailSender = mock(JavaMailSender.class);
    private final MailLogRepository mailLogs = mock(MailLogRepository.class);

    @BeforeEach
    void setUp() {
        when(userService.getUuid("jdoe")).thenReturn("u1");
        when(mailSender.createMimeMessage()).thenAnswer(invocation -> new MimeMessage((Session) null));
    }

    private MockMvc mvc(boolean enabled) {
        var properties = new ZiaMailProperties(enabled, "no-reply-zia@zas.admin.ch", List.of("zas.admin.ch"),
                new ZiaMailProperties.Verification(Duration.ofMinutes(15), 5, Duration.ofSeconds(60)), 20,
                DataSize.ofMegabytes(10), true);
        var userEmailService = new UserEmailService(mock(UserRepository.class),
                mock(EmailVerificationRepository.class), mailSender, properties);
        var service = new MailDraftService(userEmailService, mailAttachments,
                new MailSendService(mailSender, mailLogs, properties));
        return MockMvcBuilders.standaloneSetup(new MailDraftController(userService, service))
                .setControllerAdvice(new ExceptionsHandler())
                .build();
    }

    @Test
    void draft_returnsAnUnsentEmlNamedAfterTheSubject() throws Exception {
        var reference = new MailAttachments.Reference("a1", "pdf", null);
        when(mailAttachments.resolve("u1", "c1", List.of(reference))).thenReturn(
                List.of(new MailSendService.Attachment("note.pdf", "application/pdf", new byte[]{1})));

        var eml = mvc(true).perform(post(URL).principal(JDOE).contentType(MediaType.APPLICATION_JSON).content("""
                        {"to": [" Ext@Example.org ", ""], "cc": ["ext@example.org", "eva.rossi@zas.admin.ch"],
                         "subject": "Rapport : mars", "body": "**Bonjour**",
                         "attachments": [{"artifactId": "a1", "format": "pdf"}]}"""))
                .andExpect(status().isOk())
                .andExpect(content().contentType("message/rfc822"))
                .andExpect(header().string("Content-Disposition", containsString("Rapport%20_%20mars.eml")))
                .andExpect(header().string("Cache-Control", "no-store"))
                .andReturn().getResponse().getContentAsByteArray();

        var message = new MimeMessage((Session) null, new ByteArrayInputStream(eml));
        assertThat(message.getHeader("X-Unsent")).containsExactly("1");
        assertThat(message.getFrom()).isNull();
        assertThat(message.getRecipients(Message.RecipientType.TO))
                .containsExactly(new InternetAddress("ext@example.org"));
        assertThat(message.getRecipients(Message.RecipientType.CC))
                .containsExactly(new InternetAddress("eva.rossi@zas.admin.ch"));
        assertThat(message.getSubject()).isEqualTo("Rapport : mars");
        verify(mailSender, never()).send(any(MimeMessage.class));
        verifyNoInteractions(mailLogs);
    }

    @Test
    void draft_withoutRecipientsNorAttachments_isAccepted() throws Exception {
        mvc(true).perform(post(URL).principal(JDOE).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subject\": \"Info\", \"body\": \"Texte\"}"))
                .andExpect(status().isOk());
    }

    @Test
    void draft_malformedAddress_isBadRequest() throws Exception {
        mvc(true).perform(post(URL).principal(JDOE).contentType(MediaType.APPLICATION_JSON).accept(EML)
                        .content("{\"to\": [\"Anne <anne@zas.admin.ch>\"], \"subject\": \"Objet\", \"body\": \"Texte\"}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.MESSAGE").value("EMAIL_INVALID"));
    }

    @Test
    void draft_refusedAttachment_isBadRequestWithTheReason() throws Exception {
        when(mailAttachments.resolve(eq("u1"), eq("c1"), anyList()))
                .thenThrow(new MailRequestException("artefact « x » introuvable dans cette conversation."));

        mvc(true).perform(post(URL).principal(JDOE).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subject\": \"Objet\", \"body\": \"Texte\", \"attachments\": [{\"artifactId\": \"x\"}]}"))
                .andExpect(status().isBadRequest())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.MESSAGE").value("artefact « x » introuvable dans cette conversation."));
    }

    @Test
    void draft_mailDisabled_isNotFound() throws Exception {
        mvc(false).perform(post(URL).principal(JDOE).contentType(MediaType.APPLICATION_JSON).accept(EML)
                        .content("{\"subject\": \"Objet\", \"body\": \"Texte\"}"))
                .andExpect(status().isNotFound())
                .andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
                .andExpect(jsonPath("$.MESSAGE").value("MAIL_DISABLED"));
        verifyNoInteractions(mailAttachments);
    }
}
