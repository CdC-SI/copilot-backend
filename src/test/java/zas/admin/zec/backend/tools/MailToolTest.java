package zas.admin.zec.backend.tools;

import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.mockito.ArgumentCaptor;
import org.springframework.ai.chat.model.ToolContext;
import org.springframework.mail.javamail.JavaMailSender;
import org.springframework.util.unit.DataSize;
import zas.admin.zec.backend.actions.artifact.Artifact;
import zas.admin.zec.backend.actions.artifact.ArtifactController;
import zas.admin.zec.backend.actions.artifact.ArtifactException;
import zas.admin.zec.backend.actions.artifact.ArtifactExporter;
import zas.admin.zec.backend.actions.artifact.ArtifactService;
import zas.admin.zec.backend.actions.artifact.PresentationRenderer;
import zas.admin.zec.backend.actions.converse.AttachmentStatus;
import zas.admin.zec.backend.actions.mail.MailAttachments;
import zas.admin.zec.backend.actions.mail.MailSendService;
import zas.admin.zec.backend.actions.mail.MailSendService.OutgoingMail;
import zas.admin.zec.backend.actions.mail.UserEmailService;
import zas.admin.zec.backend.config.properties.ZiaMailProperties;
import zas.admin.zec.backend.persistence.entity.UserEntity;
import zas.admin.zec.backend.persistence.repository.AttachmentRepository;
import zas.admin.zec.backend.persistence.repository.EmailVerificationRepository;
import zas.admin.zec.backend.persistence.repository.UserRepository;

import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doReturn;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

/** F25b : tool {@code send_email} : contrôles des destinataires, du contenu et des pièces jointes avant l'envoi. */
class MailToolTest {

    private static final String USER = "u1";
    private static final String CONVERSATION = "c1";
    private static final String USER_ADDRESS = "anne.dupont@zas.admin.ch";
    private static final String PAUL = "paul.martin@zas.admin.ch";
    private static final UUID DOCUMENT_ID = UUID.randomUUID();
    private static final UUID PRESENTATION_ID = UUID.randomUUID();

    private final UserRepository users = mock(UserRepository.class);
    private final MailSendService mailSendService = mock(MailSendService.class);
    private final ArtifactService artifactService = mock(ArtifactService.class);
    private final ArtifactExporter exporter = mock(ArtifactExporter.class);
    private final PresentationRenderer renderer = mock(PresentationRenderer.class);
    private final AttachmentRepository attachmentRepository = mock(AttachmentRepository.class);
    private final UserEntity user = new UserEntity();
    private MailTool tool;

    @BeforeEach
    void setUp() {
        var properties = new ZiaMailProperties(true, "no-reply-zia@zas.admin.ch", List.of("zas.admin.ch"),
                new ZiaMailProperties.Verification(Duration.ofMinutes(15), 5, Duration.ofSeconds(60)), 3,
                DataSize.ofMegabytes(1), true);
        var userEmailService = new UserEmailService(users, mock(EmailVerificationRepository.class),
                mock(JavaMailSender.class), properties);
        tool = new MailTool(userEmailService, mailSendService,
                new MailAttachments(artifactService, exporter, renderer, attachmentRepository, properties), properties);
        user.setEmail(USER_ADDRESS);
        when(users.findById(USER)).thenReturn(Optional.of(user));
        when(mailSendService.send(any(), any(), any())).thenReturn(true);
        doThrow(ArtifactException.notFound()).when(artifactService).get(eq(USER), eq(CONVERSATION), any());
        artifact(DOCUMENT_ID, Artifact.DOCUMENT, "Note: AVS");
        artifact(PRESENTATION_ID, Artifact.PRESENTATION, "Bilan");
        when(exporter.export(any(), any())).thenReturn(new byte[]{1});
        when(renderer.pptx(any())).thenReturn(new byte[]{2});
        when(attachmentRepository.findFilesByConversationIdAndUserId(CONVERSATION, USER)).thenReturn(List.of(
                upload(1, "note.pdf", AttachmentStatus.PROCESSED, 3), upload(2, "note.pdf.txt", AttachmentStatus.PROCESSED, 3),
                upload(3, "brouillon.docx", AttachmentStatus.PENDING, 3),
                upload(4, "gros.zip", AttachmentStatus.PROCESSED, DataSize.ofMegabytes(1).toBytes()),
                upload(5, "double.pdf", AttachmentStatus.PROCESSED, 3), upload(6, "DOUBLE.pdf", AttachmentStatus.PROCESSED, 3)));
        when(attachmentRepository.findFileBytesById(1L)).thenReturn(Optional.of(new byte[3]));
    }

    private void artifact(UUID id, String type, String title) {
        doReturn(new Artifact(id, USER, CONVERSATION, type, title, "contenu", Instant.now(), Instant.now()))
                .when(artifactService).get(USER, CONVERSATION, id);
    }

    private static AttachmentRepository.AttachmentFile upload(long id, String filename, AttachmentStatus status,
                                                              long size) {
        return new AttachmentRepository.AttachmentFile() {
            public Long getId() { return id; }
            public String getFilename() { return filename; }
            public Long getFileSize() { return size; }
            public AttachmentStatus getStatus() { return status; }
        };
    }

    private static ToolContext context() {
        Map<String, Object> context = new HashMap<>();
        context.put(ToolContextKeys.CTX_USER_ID, USER);
        context.put(ToolContextKeys.CTX_CONVERSATION_ID, CONVERSATION);
        return new ToolContext(context);
    }

    private String send(List<String> to, List<String> cc, String subject, List<MailTool.Attachment> attachments) {
        return tool.sendEmail(to, cc, subject, "Bonjour,\n\nCordialement", attachments, context());
    }

    private OutgoingMail sentMail() {
        var captor = ArgumentCaptor.forClass(OutgoingMail.class);
        verify(mailSendService).send(eq(USER), eq(CONVERSATION), captor.capture());
        return captor.getValue();
    }

    @Test
    void sendsTheMailFromTheUserAddressWithTheResolvedAttachments() {
        var result = send(List.of(" Paul.Martin@zas.admin.ch ", PAUL), List.of("eva.rossi@zas.admin.ch", PAUL),
                "Rapport\nmensuel", List.of(new MailTool.Attachment(DOCUMENT_ID.toString(), null, null),
                        new MailTool.Attachment(DOCUMENT_ID.toString(), "PDF", null),
                        new MailTool.Attachment(PRESENTATION_ID.toString(), null, null),
                        new MailTool.Attachment(DOCUMENT_ID.toString(), "PDF", null),
                        new MailTool.Attachment(null, null, "NOTE.pdf")));

        var mail = sentMail();
        assertThat(mail.userAddress()).isEqualTo(USER_ADDRESS);
        assertThat(mail.to()).containsExactly(PAUL);
        assertThat(mail.cc()).containsExactly("eva.rossi@zas.admin.ch");
        assertThat(mail.subject()).isEqualTo("Rapport mensuel");
        assertThat(mail.body()).isEqualTo("Bonjour,\n\nCordialement");
        assertThat(mail.attachments()).extracting(MailSendService.Attachment::filename)
                .containsExactly("Note_ AVS.docx", "Note_ AVS.pdf", "Bilan.pptx", "note.pdf");
        assertThat(mail.attachments()).extracting(MailSendService.Attachment::contentType)
                .containsExactly(ArtifactExporter.Format.DOCX.mediaType(), "application/pdf",
                        ArtifactController.PPTX_MEDIA_TYPE, "application/pdf");
        assertThat(result).startsWith("Mail envoyé à " + PAUL + ", en copie eva.rossi@zas.admin.ch")
                .contains("objet « Rapport mensuel »", "pièces jointes : Note_ AVS.docx, Note_ AVS.pdf, Bilan.pptx, "
                        + "note.pdf");
    }

    @Test
    void invalidRecipientsOrContentAreRefusedWithoutSending() {
        assertThat(send(List.of("Paul <" + PAUL + ">"), null, "Objet", null)).contains("adresse « Paul <" + PAUL
                + "> » invalide");
        assertThat(send(List.of("paul@gmail.com"), null, "Objet", null))
                .contains("hors des domaines autorisés (zas.admin.ch)");
        assertThat(send(List.of(" "), List.of(PAUL), "Objet", null)).contains("aucun destinataire");
        assertThat(send(List.of(PAUL, "a@zas.admin.ch"), List.of("b@zas.admin.ch", "c@zas.admin.ch"), "Objet", null))
                .contains("3 destinataires au plus");
        assertThat(send(List.of(PAUL), null, " ", null)).contains("objet et corps du mail requis");

        verify(mailSendService, never()).send(any(), any(), any());
    }

    @Test
    void attachmentsOutsideTheConversationOrUnavailableAreRefused() {
        assertThat(send(List.of(PAUL), null, "Objet", List.of(new MailTool.Attachment(UUID.randomUUID().toString(),
                null, null)))).contains("introuvable dans cette conversation");
        assertThat(send(List.of(PAUL), null, "Objet", List.of(new MailTool.Attachment("abc", null, null))))
                .contains("artefact « abc » introuvable");
        assertThat(send(List.of(PAUL), null, "Objet", List.of(new MailTool.Attachment(PRESENTATION_ID.toString(),
                "pdf", null)))).contains("une présentation se joint au format pptx");
        assertThat(send(List.of(PAUL), null, "Objet", List.of(new MailTool.Attachment(DOCUMENT_ID.toString(),
                "pptx", null)))).contains("pièce jointe « Note: AVS » : Format d'export inconnu");
        assertThat(send(List.of(PAUL), null, "Objet", List.of(new MailTool.Attachment(null, null, "brouillon.docx"))))
                .contains("le fichier « brouillon.docx » n'est pas disponible");
        assertThat(send(List.of(PAUL), null, "Objet", List.of(new MailTool.Attachment(null, null, "note"))))
                .contains("aucun fichier joint nommé exactement « note » ; fichiers disponibles : note.pdf, "
                        + "note.pdf.txt, brouillon.docx");
        assertThat(send(List.of(PAUL), null, "Objet", List.of(new MailTool.Attachment(null, null, "double.pdf"))))
                .contains("plusieurs fichiers joints nommés « double.pdf »");
        assertThat(send(List.of(PAUL), null, "Objet", List.of(new MailTool.Attachment(null, null, " "))))
                .contains("pièce jointe sans artifactId ni filename");
        assertThat(send(List.of(PAUL), null, "Objet", List.of(new MailTool.Attachment(null, null, "note.pdf"),
                new MailTool.Attachment(null, null, "gros.zip")))).contains("trop volumineuses (1 Mo au plus");

        verify(mailSendService, never()).send(any(), any(), any());
        verify(attachmentRepository, never()).findFileBytesById(4L);
    }

    @Test
    void refusedWithoutValidatedAddressContextOrBudgetAndWhenTheSendFails() {
        assertThat(tool.sendEmail(List.of(PAUL), null, "Objet", "Corps", null, new ToolContext(Map.of())))
                .isEqualTo(MailTool.CONTEXT_MISSING);
        assertThat(tool.sendEmail(List.of(PAUL), null, "Objet", "Corps", null,
                new ToolContext(Map.of(ToolContextKeys.CTX_TOOL_CALL_BUDGET, new AtomicInteger(0)))))
                .isEqualTo(ToolCallBudget.EXHAUSTED_MESSAGE);

        when(mailSendService.send(any(), any(), any())).thenReturn(false);
        assertThat(send(List.of(PAUL), null, "Objet", null)).isEqualTo(MailTool.SEND_FAILED);

        user.setEmail(null);
        assertThat(send(List.of(PAUL), null, "Objet", null)).isEqualTo(MailTool.NO_ADDRESS);
    }

    /** F25d : offert sans adresse validée (brouillon ouvert dans Outlook), tant que les mails sont activés. */
    @Test
    void availableWheneverMailIsEnabledEvenWithoutAValidatedAddress() {
        user.setEmail(null);
        assertThat(tool.available(USER)).isTrue();
        assertThat(tool.available(null)).isFalse();

        var disabled = new ZiaMailProperties(false, "no-reply-zia@zas.admin.ch", List.of("zas.admin.ch"),
                new ZiaMailProperties.Verification(Duration.ofMinutes(15), 5, Duration.ofSeconds(60)), 3,
                DataSize.ofMegabytes(1), true);
        var userEmailService = new UserEmailService(users, mock(EmailVerificationRepository.class),
                mock(JavaMailSender.class), disabled);
        assertThat(new MailTool(userEmailService, mailSendService, mock(MailAttachments.class), disabled)
                .available(USER)).isFalse();
    }
}
