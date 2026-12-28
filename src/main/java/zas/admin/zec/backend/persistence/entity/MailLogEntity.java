package zas.admin.zec.backend.persistence.entity;

import jakarta.persistence.*;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** Envoi d'un mail depuis le chat (F25b), sans le corps ni le contenu des pièces jointes (nLPD). */
@Getter
@Setter
@Entity
@Table(name = "mail_log")
public class MailLogEntity {

    public enum Status { SENT, FAILED }

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    private Long id;

    @Column(name = "user_uuid", nullable = false)
    private String userUuid;

    @Column(name = "conversation_id")
    private String conversationId;

    /** Destinataires (à, puis cc), séparés par des virgules. */
    @Column(name = "recipients", nullable = false)
    private String recipients;

    @Column(name = "subject")
    private String subject;

    /** Nom et taille des pièces jointes, séparés par des virgules. */
    @Column(name = "attachments")
    private String attachments;

    @Enumerated(EnumType.STRING)
    @Column(name = "status", nullable = false)
    private Status status;

    /** Type de l'erreur d'envoi. */
    @Column(name = "error")
    private String error;

    @Column(name = "sent_at", nullable = false)
    private Instant sentAt;
}
