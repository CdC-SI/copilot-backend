package zas.admin.zec.backend.persistence;

import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import zas.admin.zec.backend.actions.authorize.UserStatus;
import zas.admin.zec.backend.persistence.entity.EmailVerificationEntity;
import zas.admin.zec.backend.persistence.entity.UserEntity;
import zas.admin.zec.backend.persistence.repository.EmailVerificationRepository;
import zas.admin.zec.backend.persistence.repository.UserRepository;
import zas.admin.zec.backend.tools.document.AbstractDocumentLookupIT;

import java.time.Instant;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;

/** Adresse mail de l'utilisateur (V31, F25a) : lecture verrouillée, mise à jour de la seule adresse et purge. */
class UserEmailRepositoryIT extends AbstractDocumentLookupIT {

    private static final Instant NOW = Instant.parse("2026-12-28T10:00:00Z");

    @Autowired
    private UserRepository users;

    @Autowired
    private EmailVerificationRepository verifications;

    @Autowired
    private EntityManager entityManager;

    @Test
    void updateEmail_changesOnlyTheAddress_andAStaleSaveKeepsIt() {
        var user = new UserEntity();
        user.setUuid("u-mail");
        user.setUsername("jmail");
        user.setStatus(UserStatus.ACTIVE);
        user.setRoles(List.of("USER"));
        user.setOrganizations(List.of("ZAS"));
        users.saveAndFlush(user);
        entityManager.clear();

        var stale = users.findByUsernameForUpdate("jmail").orElseThrow();
        assertThat(users.updateEmail(stale.getUuid(), "j.mail@zas.admin.ch")).isEqualTo(1);

        // Sauvegarde périmée (ex. action d'administration) : l'adresse validée entre-temps n'est pas écrasée.
        stale.setStatus(UserStatus.INACTIVE);
        users.saveAndFlush(stale);
        entityManager.clear();

        assertThat(users.findById("u-mail")).hasValueSatisfying(saved -> {
            assertThat(saved.getEmail()).isEqualTo("j.mail@zas.admin.ch");
            assertThat(saved.getStatus()).isEqualTo(UserStatus.INACTIVE);
            assertThat(saved.getRoles()).containsExactly("USER");
        });
        assertThat(users.findByUsernameForUpdate("nobody")).isEmpty();
    }

    @Test
    void deleteFinished_keepsPendingCodesAndTheResendDelay() {
        verifications.saveAndFlush(verification("consumed-old", null, NOW.minusSeconds(120), NOW.plusSeconds(600)));
        verifications.saveAndFlush(verification("expired-old", "hash", NOW.minusSeconds(1200), NOW.minusSeconds(1)));
        verifications.saveAndFlush(verification("pending-old", "hash", NOW.minusSeconds(120), NOW.plusSeconds(600)));
        verifications.saveAndFlush(verification("consumed-recent", null, NOW.minusSeconds(30), NOW.plusSeconds(600)));

        assertThat(verifications.deleteFinished(NOW.minusSeconds(60), NOW)).isEqualTo(2);
        entityManager.clear();

        assertThat(verifications.findAll()).extracting(EmailVerificationEntity::getUserUuid)
                .containsExactlyInAnyOrder("pending-old", "consumed-recent");
    }

    private static EmailVerificationEntity verification(String userUuid, String codeHash, Instant sentAt, Instant expiresAt) {
        var verification = new EmailVerificationEntity();
        verification.setUserUuid(userUuid);
        verification.setEmail(codeHash == null ? null : userUuid + "@zas.admin.ch");
        verification.setCodeHash(codeHash);
        verification.setSentAt(sentAt);
        verification.setExpiresAt(expiresAt);
        return verification;
    }
}