package zas.admin.zec.backend.persistence.entity;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.Getter;
import lombok.Setter;

import java.time.Instant;

/** Dernière demande de validation d'adresse mail (F25a), une par utilisateur. */
@Getter
@Setter
@Entity
@Table(name = "email_verification")
public class EmailVerificationEntity {

    @Id
    @Column(name = "user_uuid")
    private String userUuid;

    /** Adresse à valider ; {@code null} une fois le code consommé. */
    @Column(name = "email")
    private String email;

    /** Empreinte SHA-256 (hexadécimal) du code ; {@code null} une fois le code consommé. */
    @Column(name = "code_hash")
    private String codeHash;

    @Column(name = "sent_at", nullable = false)
    private Instant sentAt;

    @Column(name = "expires_at", nullable = false)
    private Instant expiresAt;

    @Column(name = "attempts", nullable = false)
    private int attempts;
}
